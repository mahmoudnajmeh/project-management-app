import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

test.use({ viewport: { width: 1280, height: 600 }, trace: 'off', screenshot: 'off', video: 'off' });

test('project entries open Overview at the top and members use provider and uploaded profile photos', async ({ page, request }) => {
  const api = 'http://localhost:8080/api';
  const suffix = randomUUID().replaceAll('-', '').slice(0, 12);
  const picture = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64');
  const providerPhoto = `https://lh3.googleusercontent.com/a/projectflow-${suffix}?sz=128`;
  async function account(lastName: string) {
    const username = `project_${lastName.toLowerCase()}_${suffix}`;
    const password = `Project!9${randomUUID()}`;
    const registered = await request.post(`${api}/auth/register`, {
      data: { username, password, email: `${username}@example.test`, firstName: 'Profile', lastName },
    });
    await expect(registered).toBeOK();
    const login = await request.post(`${api}/auth/login`, { data: { username, password } });
    await expect(login).toBeOK();
    const { token } = await login.json();
    const headers = { Authorization: `Bearer ${token}` };
    const profile = await request.get(`${api}/users/me`, { headers });
    await expect(profile).toBeOK();
    return { token, headers, user: await profile.json() };
  }
  const owner = await account('Owner');
  const peer = await account('Uploaded');
  const uploaded = await request.post(`${api}/users/me/profile-picture`, {
    headers: peer.headers,
    multipart: { file: { name: 'profile.png', mimeType: 'image/png', buffer: picture } },
  });
  await expect(uploaded).toBeOK();
  const teamResponse = await request.post(`${api}/teams`, {
    headers: owner.headers, data: { name: `Project avatars ${suffix}`, description: 'Project profile verification' },
  });
  await expect(teamResponse).toBeOK();
  const team = await teamResponse.json();
  let projectId: number | undefined;
  try {
    await expect(await request.post(`${api}/teams/${team.id}/members/${peer.user.id}`, { headers: owner.headers })).toBeOK();
    const created = await request.post(`${api}/projects`, {
      headers: owner.headers,
      data: { name: `Project details ${suffix}`, description: 'Project navigation and profile photo verification. '.repeat(4), teamId: team.id },
    });
    await expect(created).toBeOK();
    const project = await created.json();
    projectId = project.id;
    await page.route('https://lh3.googleusercontent.com/**', route => route.fulfill({ contentType: 'image/png', body: picture }));
    await page.route('**/api/teams/my-teams', async route => {
      const response = await route.fetch();
      const teams = await response.json();
      const withProviderPhoto = (member: { id: number }) => member?.id === owner.user.id
        ? { ...member, profilePictureFileName: null, profilePicturePath: null, profilePictureUrl: providerPhoto }
        : member;
      await route.fulfill({ response, json: teams.map((item: { createdBy: { id: number }; members: { id: number }[] }) => ({
        ...item, createdBy: withProviderPhoto(item.createdBy), members: item.members.map(withProviderPhoto),
      })) });
    });
    await page.addInitScript(({ token, user, id }) => {
      localStorage.setItem('token', token);
      localStorage.setItem('user', JSON.stringify(user));
      localStorage.setItem(`projectflow.ui.v1:projects.${id}.tab`, JSON.stringify('team'));
    }, { token: owner.token, user: owner.user, id: project.id });
    const main = page.getByRole('main');
    async function expectOverview() {
      await expect(main.getByRole('heading', { name: 'Project Owner', exact: true })).toBeVisible();
      await expect(main.getByRole('heading', { name: 'Team Members', exact: true })).toHaveCount(0);
      await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(0);
    }
    async function expectPhotos() {
      await expect(main.getByRole('img', { name: owner.user.username, exact: true })).toHaveAttribute('src', providerPhoto);
      await expect(main.getByRole('img', { name: peer.user.username, exact: true })).toHaveAttribute('src', /\/api\/users\/profile-picture\//);
      for (const username of [owner.user.username, peer.user.username]) {
        await expect.poll(() => main.getByRole('img', { name: username, exact: true }).evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth > 0)).toBe(true);
      }
    }
    await page.goto('/projects');
    await main.getByRole('button', { name: 'View Project', exact: true }).click();
    await expectOverview();
    await main.getByRole('button', { name: 'Team (2)', exact: true }).click();
    await expectPhotos();
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    await expect.poll(() => page.evaluate(() => window.scrollY)).toBeGreaterThan(0);
    await page.getByRole('complementary').getByRole('button', { name: new RegExp(project.name) }).click();
    await expectOverview();
    await main.getByRole('button', { name: 'Team (2)', exact: true }).click();
    await page.getByRole('link', { name: 'Projects', exact: true }).click();
    await main.getByRole('button', { name: 'View Project', exact: true }).click();
    await expectOverview();
    await page.reload();
    await expectOverview();
    await main.getByRole('button', { name: 'Team (2)', exact: true }).click();
    await expectPhotos();
    await expect(await request.delete(`${api}/users/me/profile-picture`, { headers: peer.headers })).toBeOK();
    await page.reload();
    await expectOverview();
    await main.getByRole('button', { name: 'Team (2)', exact: true }).click();
    await expect(main.getByRole('img', { name: peer.user.username, exact: true })).toHaveCount(0);
    await expect(main.getByText('PU', { exact: true })).toBeVisible();
  } finally {
    if (projectId) await request.delete(`${api}/projects/${projectId}`, { headers: owner.headers });
    await request.delete(`${api}/teams/${team.id}`, { headers: owner.headers });
    await request.delete(`${api}/users/me/profile-picture`, { headers: peer.headers });
  }
});
