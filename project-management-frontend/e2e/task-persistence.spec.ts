import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

test('a signed-in user can create a task that persists after reloading', async ({ page, request }) => {
  // Only run against the local, disposable services. No production credentials or mocks.
  const api = 'http://localhost:8080/api';
  const suffix = randomUUID().replaceAll('-', '').slice(0, 16);
  const username = `ci_${suffix}`;
  const password = `Ci!9${randomUUID()}`;
  const projectName = `CI project ${suffix}`;
  const taskTitle = `Persistent task ${suffix}`;

  const registration = await request.post(`${api}/auth/register`, {
    data: { username, password, email: `${username}@example.test`, firstName: 'CI', lastName: 'Tester' },
  });
  await expect(registration).toBeOK();
  const user = await registration.json();

  await page.goto('/login');
  await page.getByPlaceholder('Enter your username').fill(username);
  await page.getByPlaceholder('Enter your password').fill(password);
  const loginResponse = page.waitForResponse(response =>
    response.url().endsWith('/api/auth/login') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  const login = await loginResponse;
  expect(login.ok(), await login.text()).toBe(true);
  await expect(page).toHaveURL(/\/dashboard$/);

  // Seed the prerequisite project with the real token obtained by the browser login.
  const token = await page.evaluate(() => localStorage.getItem('token'));
  expect(token).toBeTruthy();
  const headers = { Authorization: `Bearer ${token}` };
  const projectResponse = await request.post(`${api}/projects`, {
    headers, data: { name: projectName, description: 'Isolated browser test project' },
  });
  await expect(projectResponse).toBeOK();
  const project = await projectResponse.json();

  try {
    await page.goto('/tasks');
    await page.getByRole('button', { name: 'New Task', exact: true }).first().click();
    const form = page.getByRole('dialog', { name: 'Create New Task' });
    await form.getByPlaceholder('Enter task title').fill(taskTitle);
    await form.getByPlaceholder('Describe the task...').fill('Created through the browser and stored in MySQL.');
    await form.getByLabel('Project', { exact: true }).selectOption(String(project.id));
    await expect(form.getByLabel('Assign To')).toBeEnabled();
    await form.getByLabel('Assign To').selectOption(String(user.id));

    const savedResponse = page.waitForResponse(response =>
      response.url().endsWith('/api/tasks') && response.request().method() === 'POST');
    await form.getByRole('button', { name: 'Create Task', exact: true }).click();
    const saved = await savedResponse;
    expect(saved.ok(), await saved.text()).toBe(true);
    const task = await saved.json();
    await expect(form).toBeHidden();
    await expect(page.getByRole('heading', { name: taskTitle, exact: true })).toBeVisible();

    await page.reload();
    await expect(page.getByRole('heading', { name: taskTitle, exact: true })).toBeVisible();
    const persistedResponse = await request.get(`${api}/tasks/${task.id}`, { headers });
    await expect(persistedResponse).toBeOK();
    const persisted = await persistedResponse.json();
    expect(persisted.title).toBe(taskTitle);
    expect(persisted.project.id).toBe(project.id);
    expect(persisted.assignedUser.id).toBe(user.id);
  } finally {
    // Project deletion also removes its tasks; CI destroys the account with the database.
    const cleanup = await request.delete(`${api}/projects/${project.id}`, { headers });
    await expect(cleanup).toBeOK();
  }
});
