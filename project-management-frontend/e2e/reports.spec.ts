import { test, expect, type Page } from '@playwright/test';

const user = { id: 41, username: 'report-reader', firstName: 'Report', lastName: 'Reader', role: 'ROLE_USER' };
const project = { id: 51, name: 'Report project', description: 'Report browser test', status: 'IN_PROGRESS', createdBy: user };
const tasks = ['DONE', 'DONE', 'IN_PROGRESS'].map((status, index) => ({
  id: index + 61, title: `Report task ${index + 1}`, status, priority: 'MEDIUM', project, assignedUser: user,
}));

async function prepare(page: Page, taskResponse: 'success' | 'failure' | 'timeout' = 'success') {
  await page.addInitScript(() => {
    localStorage.clear();
    localStorage.setItem('token', 'report-browser-test-session');
  });
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname;
    if (!path.startsWith('/api/')) return route.continue();
    if (path === '/api/users/me') return route.fulfill({ json: user });
    if (path === '/api/projects/my-projects' || path === '/api/projects') return route.fulfill({ json: [project] });
    if (path === '/api/tasks/project/51') {
      if (taskResponse === 'timeout') return;
      if (taskResponse === 'failure') return route.fulfill({ status: 503, json: { message: 'Unavailable' } });
      return route.fulfill({ json: tasks });
    }
    if (path.includes('/unread/count')) return route.fulfill({ json: 0 });
    return route.fulfill({ json: [] });
  });
}

test('reports open with a valid token and no cached user profile', async ({ page }) => {
  await prepare(page);
  await page.goto('/reports');
  await expect(page.getByRole('heading', { name: 'Reports & Analytics', exact: true })).toBeVisible();
  await expect(page.getByText('2 of 3 tasks done', { exact: true })).toBeVisible();
  await expect(page.getByText('2 of 3 tasks done · 67% · In progress', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Export', exact: true })).toBeEnabled();
  await page.reload();
  await expect(page.getByText('2 of 3 tasks done', { exact: true })).toBeVisible();
});

test('failed report requests show a retry action instead of an endless spinner', async ({ page }) => {
  await prepare(page, 'failure');
  await page.goto('/reports');
  await expect(page.getByRole('alert').getByText(/Unable to load the report/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Try again', exact: true })).toBeVisible();
});

test('a report request that never responds times out and displays an error', async ({ page }) => {
  await prepare(page, 'timeout');
  await page.goto('/reports');
  await expect(page.getByRole('alert').getByText(/Unable to load the report/)).toBeVisible({ timeout: 25000 });
});
