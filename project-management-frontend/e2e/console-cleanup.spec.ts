import { randomUUID } from 'node:crypto';
import { Client } from '@stomp/stompjs';
import { test, expect, type WebSocket as PlaywrightWebSocket } from '@playwright/test';

test.use({ channel: 'chrome', trace: 'off', screenshot: 'off', video: 'off' });

test('team photos, sign-in, chat and notifications work without unload warnings', async ({ page, request }) => {
  const api = 'http://localhost:8080/api';
  const suffix = randomUUID().replaceAll('-', '').slice(0, 12);
  async function account(role: string) {
    const username = `console_${role}_${suffix}`;
    const password = `Console!9${randomUUID()}`;
    const registered = await request.post(`${api}/auth/register`, {
      data: { username, password, email: `${username}@example.test`, firstName: 'Console', lastName: role },
    });
    await expect(registered).toBeOK();
    const login = await request.post(`${api}/auth/login`, { data: { username, password } });
    await expect(login).toBeOK();
    const { token } = await login.json();
    const headers = { Authorization: `Bearer ${token}` };
    const profile = await request.get(`${api}/users/me`, { headers });
    await expect(profile).toBeOK();
    return { username, password, token, headers, user: await profile.json() };
  }
  const receiver = await account('receiver');
  const sender = await account('sender');
  const teams: { id: number; name: string }[] = [];
  let senderClient: Client | undefined;
  const logs: string[] = [];
  const photoRequests: string[] = [];
  const connections: { socket: PlaywrightWebSocket; subscribed: boolean; ready: boolean }[] = [];
  const incoming: string[] = [];
  const unloadWarnings: { text: string; url: string }[] = [];
  page.on('console', message => {
    logs.push(message.text());
    if (/unload/i.test(message.text())) unloadWarnings.push({ text: message.text(), url: message.location().url });
  });
  page.on('request', req => { if (/\/teams\/\d+\/photo$/.test(req.url())) photoRequests.push(req.url()); });
  page.on('websocket', socket => {
    if (new URL(socket.url()).pathname !== '/ws/websocket') return;
    const connection = { socket, subscribed: false, ready: false };
    connections.push(connection);
    socket.on('framesent', frame => {
      if (String(frame.payload).includes('/user/queue/notifications')) connection.subscribed = true;
    });
    socket.on('framereceived', frame => {
      const payload = String(frame.payload);
      incoming.push(payload);
      if (!connection.subscribed || !payload.startsWith('MESSAGE')) return;
      const body = payload.split('\n\n')[1]?.replace(/\u0000$/, '');
      if (!body) return;
      const message = JSON.parse(body);
      if (message.type === 'SNAPSHOT') connection.ready = true;
    });
  });
  await page.addInitScript(() => {
    const sockets: WebSocket[] = [];
    const NativeWebSocket = window.WebSocket;
    window.WebSocket = class extends NativeWebSocket {
      constructor(url: string | URL, protocols?: string | string[]) {
        super(url, protocols);
        sockets.push(this);
      }
    };
    Object.assign(window, { projectflowTestSockets: sockets });
  });
  try {
    for (const kind of ['Default', 'Saved']) {
      const created = await request.post(`${api}/teams`, {
        headers: receiver.headers, data: { name: `${kind} photo ${suffix}`, description: 'Console verification' },
      });
      await expect(created).toBeOK();
      teams.push(await created.json());
    }
    await expect(await request.post(`${api}/teams/${teams[0].id}/members/${sender.user.id}`, { headers: receiver.headers })).toBeOK();
    const uploaded = await request.post(`${api}/teams/${teams[1].id}/photo`, {
      headers: receiver.headers,
      multipart: { file: { name: 'avatar.png', mimeType: 'image/png', buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64') } },
    });
    await expect(uploaded).toBeOK();
    const metadata = await request.get(`${api}/teams/my-teams`, { headers: receiver.headers });
    const myTeams = await metadata.json();
    expect(myTeams.find((team: { id: number }) => team.id === teams[0].id).teamPhotoFileName).toBeNull();
    expect(myTeams.find((team: { id: number }) => team.id === teams[1].id).teamPhotoFileName).toBeTruthy();
    await expect(await request.get(`${api}/teams/${teams[1].id}/photo`, { headers: receiver.headers })).toBeOK();

    await page.goto('/dashboard');
    await expect(page).toHaveURL(/\/login$/);
    await page.getByPlaceholder('Enter your username').fill(receiver.username);
    await page.getByPlaceholder('Enter your password').fill(receiver.password);
    await page.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(page).toHaveURL(/\/dashboard$/);
    await expect(page.getByRole('button', { name: 'Open AI Assistant' })).toBeVisible();
    await page.getByRole('button', { name: 'Open AI Assistant' }).click();
    await expect(page.getByRole('textbox', { name: 'Question for AI assistant' })).toBeVisible();
    await page.getByRole('dialog', { name: 'AI Assistant', exact: true }).getByRole('button', { name: 'Close dialog' }).click();
    await page.getByRole('link', { name: 'Team', exact: true }).click();
    await page.getByRole('button', { name: /My Teams/ }).click();
    await expect(page.getByRole('heading', { name: teams[0].name, exact: true })).toBeVisible();
    await expect(page.getByRole('img', { name: teams[1].name, exact: true })).toBeVisible();
    await expect.poll(() => page.getByRole('img', { name: teams[1].name, exact: true }).evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth > 0)).toBe(true);
    expect(photoRequests.filter(url => url.endsWith(`/teams/${teams[0].id}/photo`))).toHaveLength(0);
    await page.getByRole('button', { name: /All Members/ }).click();
    await page.getByRole('button', { name: /My Teams/ }).click();
    expect(photoRequests.filter(url => url.endsWith(`/teams/${teams[0].id}/photo`))).toHaveLength(0);
    await expect.poll(() => connections.some(connection => connection.ready && !connection.socket.isClosed())).toBe(true);

    senderClient = new Client({ brokerURL: 'ws://localhost:8080/ws/websocket', connectHeaders: { Authorization: `Bearer ${sender.token}` }, reconnectDelay: 0 });
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => reject(Error('Sender did not connect')), 10_000);
      senderClient!.onConnect = () => { clearTimeout(timer); resolve(); };
      senderClient!.onStompError = () => { clearTimeout(timer); reject(Error('Sender authentication failed')); };
      senderClient!.activate();
    });
    async function send(content: string, count: number) {
      senderClient!.publish({ destination: '/app/chat.send', body: JSON.stringify({ type: 'CHAT', receiverId: receiver.user.id, content, read: false }) });
      await expect.poll(() => incoming.some(frame => frame.includes(content))).toBe(true);
      await expect.poll(async () => Number(await page.getByRole('banner').getByRole('button', { name: 'Notifications', exact: true }).innerText())).toBe(count);
    }
    await send(`Before reconnect ${suffix}`, 1);
    const originalConnection = connections.at(-1)!;
    const documentStartedAt = await page.evaluate(() => performance.timeOrigin);
    const closedSockets = await page.evaluate(() => {
      const sockets = (window as unknown as { projectflowTestSockets: WebSocket[] }).projectflowTestSockets;
      const chatSockets = sockets.filter(socket => new URL(socket.url).pathname === '/ws/websocket' && socket.readyState === WebSocket.OPEN);
      chatSockets.forEach(socket => socket.close());
      return chatSockets.length;
    });
    expect(closedSockets).toBe(1);
    await expect.poll(() => originalConnection.socket.isClosed()).toBe(true);
    await expect.poll(() => {
      const connection = connections.at(-1);
      return connection !== originalConnection && connection?.ready && !connection.socket.isClosed();
    }, { timeout: 20_000 }).toBe(true);
    expect(await page.evaluate(() => performance.timeOrigin)).toBe(documentStartedAt);
    await send(`After reconnect ${suffix}`, 2);
    expect(await page.evaluate(() => performance.timeOrigin)).toBe(documentStartedAt);
    await page.getByRole('button', { name: /All Members/ }).click();
    const member = page.locator('div.rounded-lg.border').filter({ has: page.getByRole('heading', { name: 'Console sender', exact: true }) });
    await member.getByRole('button', { name: 'Message', exact: true }).click();
    await expect(page.getByText(`After reconnect ${suffix}`, { exact: true })).toBeVisible();
    await page.getByPlaceholder('Type your message...').fill(`Reply ${suffix}`);
    await page.getByPlaceholder('Type your message...').press('Enter');
    await expect.poll(async () => {
      const history = await request.get(`${api}/chat/conversation/${receiver.user.id}/${sender.user.id}`, { headers: receiver.headers });
      return (await history.json()).some((message: { content: string }) => message.content === `Reply ${suffix}`);
    }).toBe(true);
    expect(logs.some(message => /ProtectedRoute - Final check|Layout mounted, AI Assistant should be visible/.test(message))).toBe(false);
    expect(unloadWarnings).toHaveLength(0);
    expect(connections.at(-1)?.socket.isClosed()).toBe(false);
    console.log(JSON.stringify({ photoRequests: photoRequests.length, missingPhotoRequests: 0, signIn: 'passed', assistant: 'passed', liveNotifications: 2, reconnect: 'passed', chat: 'passed', unloadWarnings }));
  } finally {
    await senderClient?.deactivate();
    for (const team of teams) await request.delete(`${api}/teams/${team.id}`, { headers: receiver.headers });
  }
});
