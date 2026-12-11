import { randomUUID } from 'node:crypto';
import { test, expect, type APIRequestContext, type Page } from '@playwright/test';

const api = 'http://localhost:8080/api';

async function signIn(page: Page, request: APIRequestContext) {
  const username = `ai_${randomUUID().replaceAll('-', '').slice(0, 16)}`;
  const password = `Chat!9${randomUUID()}`;
  const registration = await request.post(`${api}/auth/register`, {
    data: { username, password, email: `${username}@example.test`, firstName: 'AI', lastName: 'Tester' },
  });
  await expect(registration).toBeOK();
  const login = await request.post(`${api}/auth/login`, { data: { username, password } });
  await expect(login).toBeOK();
  const { token } = await login.json();
  const headers = { Authorization: `Bearer ${token}` };
  const profile = await request.get(`${api}/users/me`, { headers });
  await expect(profile).toBeOK();
  const user = await profile.json();
  await page.addInitScript(({ token, user }) => {
    localStorage.setItem('token', token);
    localStorage.setItem('user', JSON.stringify(user));
  }, { token, user });
  return headers;
}

test('questions appear immediately, answers reveal in groups, and scrolling remains inside the chat', async ({ page, request }) => {
  const headers = await signIn(page, request);
  const history = Array.from({ length: 10 }, (_, index) => [
    { role: 'USER', content: `Earlier question ${index + 1}` },
    { role: 'ASSISTANT', content: `Earlier answer ${index + 1}. ` + 'Review the project plan with the team before the next milestone. '.repeat(5) },
  ]).flat();
  const created = await request.post(`${api}/ai/conversations`, { headers, data: { title: 'Reveal and scrolling verification', messages: history } });
  await expect(created).toBeOK();
  const conversation = await created.json();
  const answer = '## Project plan\n\n' + Array.from({ length: 30 }, (_, index) =>
    `### Workstream ${index + 1}\n\n` + 'Review the scope, confirm ownership, record dependencies, and share the next practical action with your team. '.repeat(3)
  ).join('\n\n') + '\n\n| Stage | Owner |\n| --- | --- |\n| Review | Team |\n\n```ts\nconst ready = true;\n```\n\n**Complete answer marker.**';
  let releaseAnswer!: () => void;
  const answerGate = new Promise<void>(resolve => { releaseAnswer = resolve; });
  let asks = 0;
  const saves: { messages: { role: string; content: string }[] }[] = [];
  await page.route('**/ai/ask', async route => {
    asks++;
    await answerGate;
    await route.fulfill({ json: { answer } });
  });
  page.on('request', event => {
    if (event.method() === 'POST' && event.url().endsWith(`/ai/conversations/${conversation.id}/messages`)) saves.push(event.postDataJSON());
  });
  try {
    await page.goto('/dashboard');
    await page.getByRole('button', { name: 'Open AI Assistant' }).click();
    const dialog = page.getByRole('dialog', { name: 'AI Assistant', exact: true });
    const log = dialog.getByRole('log', { name: 'AI conversation' });
    await expect(dialog.getByRole('combobox', { name: 'Conversation history' })).toHaveValue(String(conversation.id));
    await expect(log.getByRole('article', { name: 'Assistant message' })).toHaveCount(10);
    await expect(log.getByRole('article', { name: 'Assistant message' }).last()).toHaveAttribute('aria-busy', 'false');
    const question = 'Give me a detailed project plan with clear workstreams.';
    await dialog.getByRole('textbox', { name: 'Question for AI assistant' }).fill(question);
    await log.evaluate(panel => { panel.scrollTop = 0; panel.dispatchEvent(new Event('scroll')); });
    const outerBefore = await log.evaluate(panel => {
      const positions = [window.scrollY];
      for (let parent = panel.parentElement; parent; parent = parent.parentElement) positions.push(parent.scrollTop);
      return positions;
    });
    await dialog.getByRole('button', { name: 'Send question' }).click();
    await expect(log.getByRole('article', { name: 'Your message' }).last()).toContainText(question);
    await expect(log.getByRole('status', { name: 'AI assistant is thinking' })).toBeVisible();
    await expect(log.getByRole('article', { name: 'Your message' }).last()).toBeInViewport();
    await expect.poll(async () => log.evaluate(panel => panel.scrollHeight - panel.clientHeight - panel.scrollTop)).toBeLessThan(2);
    expect(asks).toBe(1);
    expect(saves).toHaveLength(0);
    const userPosition = await log.getByRole('article', { name: 'Your message' }).last().boundingBox();
    const loadingPosition = await log.getByRole('status', { name: 'AI assistant is thinking' }).boundingBox();
    expect(loadingPosition!.y).toBeGreaterThan(userPosition!.y);
    releaseAnswer();
    const reply = log.getByRole('article', { name: 'Assistant message' }).last();
    await expect(reply).toHaveAttribute('aria-busy', 'true');
    await expect(log.getByRole('status', { name: 'AI assistant is thinking' })).toHaveCount(0);
    const firstLength = (await reply.innerText()).length;
    expect(firstLength).toBeLessThan(answer.length / 2);
    await expect.poll(async () => (await reply.innerText()).length).toBeGreaterThan(firstLength + 50);
    await expect.poll(async () => log.evaluate(panel => panel.scrollHeight - panel.clientHeight - panel.scrollTop)).toBeLessThan(2);
    await log.hover();
    await page.mouse.wheel(0, -600);
    await expect.poll(async () => log.evaluate(panel => panel.scrollHeight - panel.clientHeight - panel.scrollTop)).toBeGreaterThan(200);
    const scrolledTop = await log.evaluate(panel => panel.scrollTop);
    await expect(reply).toHaveAttribute('aria-busy', 'true');
    await expect(reply).toHaveAttribute('aria-busy', 'false', { timeout: 7000 });
    expect(Math.abs(await log.evaluate(panel => panel.scrollTop) - scrolledTop)).toBeLessThan(3);
    const outerAfter = await log.evaluate(panel => {
      const positions = [window.scrollY];
      for (let parent = panel.parentElement; parent; parent = parent.parentElement) positions.push(parent.scrollTop);
      return positions;
    });
    expect(outerAfter).toEqual(outerBefore);
    await expect(reply.locator('table')).toHaveCount(1);
    await expect(reply.locator('pre code')).toHaveText('const ready = true;\n');
    expect(saves).toHaveLength(1);
    expect(saves[0].messages).toEqual([{ role: 'USER', content: question }, { role: 'ASSISTANT', content: answer }]);
    await expect(dialog.getByRole('button', { name: 'Send question' })).toBeDisabled();
    await expect.poll(async () => {
      const saved = await request.get(`${api}/ai/conversations/${conversation.id}`, { headers });
      return (await saved.json()).messages.at(-1)?.content;
    }).toBe(answer);
    await page.reload();
    const restored = page.getByRole('log', { name: 'AI conversation' }).getByRole('article', { name: 'Assistant message' }).last();
    await expect(restored).toContainText('Complete answer marker.');
    await expect(restored).toHaveAttribute('aria-busy', 'false');
    expect(asks).toBe(1);
    expect(saves).toHaveLength(1);
    console.log(JSON.stringify({ optimisticQuestion: 'passed', pendingIndicatorBelowQuestion: 'passed', progressiveLongAnswer: 'passed', followBottom: 'passed', manualScrollPreserved: 'passed', outerScrollUnchanged: 'passed', completeAnswerSaves: saves.length, restoredWithoutAnimation: 'passed' }));
  } finally {
    releaseAnswer();
    await request.delete(`${api}/ai/conversations`, { headers });
  }
});

test('failed questions restore the draft and history-save retries persist the complete pair without asking again', async ({ page, request }) => {
  const headers = await signIn(page, request);
  const answer = '## Recovered answer\n\nThe complete response is retained for retrying the history save.';
  let asks = 0;
  let saves = 0;
  const payloads: unknown[] = [];
  await page.route('**/ai/ask', async route => {
    asks++;
    if (asks === 1) await route.fulfill({ status: 503, json: { error: 'Temporary AI outage' } });
    else await route.fulfill({ json: { answer } });
  });
  await page.route('**/ai/conversations', async route => {
    if (route.request().method() !== 'POST') { await route.continue(); return; }
    saves++;
    payloads.push(route.request().postDataJSON());
    if (saves === 1) await route.fulfill({ status: 503, json: { error: 'Temporary save outage' } });
    else await route.continue();
  });
  try {
    await page.goto('/dashboard');
    await page.getByRole('button', { name: 'Open AI Assistant' }).click();
    const dialog = page.getByRole('dialog', { name: 'AI Assistant', exact: true });
    const log = dialog.getByRole('log', { name: 'AI conversation' });
    const input = dialog.getByRole('textbox', { name: 'Question for AI assistant' });
    const question = 'Please recover this question.';
    await input.fill(question);
    await dialog.getByRole('button', { name: 'Send question' }).click();
    await expect(input).toHaveValue(question);
    await expect(log.getByRole('article', { name: 'Your message' })).toHaveCount(0);
    await dialog.getByRole('button', { name: 'Send question' }).click();
    await expect(dialog.getByRole('button', { name: 'Retry save' })).toBeVisible();
    await expect(log.getByRole('article', { name: 'Your message' })).toHaveCount(1);
    await expect(log.getByRole('article', { name: 'Assistant message' })).toContainText('complete response');
    await dialog.getByRole('button', { name: 'Retry save' }).click();
    await expect(dialog.getByRole('button', { name: 'Retry save' })).toHaveCount(0);
    expect(asks).toBe(2);
    expect(saves).toBe(2);
    expect(payloads[0]).toEqual(payloads[1]);
    await expect.poll(async () => {
      const list = await request.get(`${api}/ai/conversations`, { headers });
      return (await list.json()).length;
    }).toBe(1);
    const list = await request.get(`${api}/ai/conversations`, { headers });
    const [conversation] = await list.json();
    const saved = await request.get(`${api}/ai/conversations/${conversation.id}`, { headers });
    expect((await saved.json()).messages.map(({ role, content }: { role: string; content: string }) => ({ role, content }))).toEqual([
      { role: 'USER', content: question }, { role: 'ASSISTANT', content: answer },
    ]);
  } finally {
    await request.delete(`${api}/ai/conversations`, { headers });
  }
});
