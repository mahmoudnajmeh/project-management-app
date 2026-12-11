import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

test.skip(process.env.PROJECTFLOW_LIVE_AI !== '1', 'Requires the real locally configured AI provider.');

test('real AI provider returns a complete answer with immediate question display and progressive reveal', async ({ page, request }) => {
  test.setTimeout(180_000);
  const api = 'http://localhost:8080/api';
  const diagnosticId = randomUUID().slice(0, 8);
  const username = `ai_live_${diagnosticId}`;
  const password = `Live!9${randomUUID()}`;
  const registered = await request.post(`${api}/auth/register`, {
    data: { username, password, email: `${username}@example.test`, firstName: 'Live', lastName: 'AI Verification' },
  });
  await expect(registered).toBeOK();
  const login = await request.post(`${api}/auth/login`, { data: { username, password } });
  await expect(login).toBeOK();
  const { token } = await login.json();
  const headers = { Authorization: `Bearer ${token}` };
  await page.addInitScript(({ token }) => localStorage.setItem('token', token), { token });
  const question = `Give a practical checklist for planning a small software project, in approximately 200 words. Do not invent application records. Diagnostic ${diagnosticId}.`;
  let savedAnswer = '';
  let saveRequests = 0;
  page.on('request', event => {
    if (event.method() === 'POST' && /\/ai\/conversations(?:\/\d+\/messages)?$/.test(event.url())) {
      saveRequests++;
      const payload = event.postDataJSON();
      savedAnswer = payload.messages.find((message: { role: string }) => message.role === 'ASSISTANT')?.content ?? '';
    }
  });
  try {
    await page.goto('/dashboard');
    await page.getByRole('button', { name: 'Open AI Assistant' }).click();
    const dialog = page.getByRole('dialog', { name: 'AI Assistant', exact: true });
    const log = dialog.getByRole('log', { name: 'AI conversation' });
    await expect(dialog.getByRole('combobox', { name: 'Conversation history' })).toBeEnabled();
    await dialog.getByRole('textbox', { name: 'Question for AI assistant' }).fill(question);
    const responsePromise = page.waitForResponse(response => response.url().endsWith('/api/ai/ask') && response.request().method() === 'POST', { timeout: 150_000 });
    const started = new Date().toISOString();
    await dialog.getByRole('button', { name: 'Send question' }).click();
    await expect(log.getByRole('article', { name: 'Your message' }).last()).toContainText(question);
    await expect(log.getByRole('status', { name: 'AI assistant is thinking' })).toBeVisible();
    await expect.poll(async () => log.evaluate(panel => panel.scrollHeight - panel.clientHeight - panel.scrollTop)).toBeLessThan(2);
    const response = await responsePromise;
    const body = await response.json();
    console.log(JSON.stringify({ diagnosticId, started, completed: new Date().toISOString(), status: response.status(), payload: response.request().postDataJSON(), response: response.ok() ? { answerCharacters: body.answer?.length } : body }));
    expect(response.request().postDataJSON()).toEqual({ question });
    expect(response.status()).toBe(200);
    expect(body.answer).toBeTruthy();
    const reply = log.getByRole('article', { name: 'Assistant message' }).last();
    await expect(reply).toHaveAttribute('aria-busy', 'true');
    const firstLength = (await reply.innerText()).length;
    await expect.poll(async () => (await reply.innerText()).length).toBeGreaterThan(firstLength);
    await expect(reply).toHaveAttribute('aria-busy', 'false', { timeout: 7000 });
    await expect.poll(() => savedAnswer).toBe(body.answer);
    expect(saveRequests).toBe(1);
    await expect.poll(async () => {
      const list = await request.get(`${api}/ai/conversations`, { headers });
      const [conversation] = await list.json();
      if (!conversation) return '';
      const saved = await request.get(`${api}/ai/conversations/${conversation.id}`, { headers });
      return (await saved.json()).messages.at(-1)?.content;
    }).toBe(body.answer);
    console.log(JSON.stringify({ diagnosticId, realProvider: true, optimisticQuestion: 'passed', panelBottom: 'passed', progressiveReveal: 'passed', completeAnswerSaved: true, answerCharacters: savedAnswer.length }));
  } finally {
    await request.delete(`${api}/ai/conversations`, { headers });
  }
});
