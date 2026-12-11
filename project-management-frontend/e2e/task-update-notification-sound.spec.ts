import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

declare global {
  interface Window {
    taskSoundTrace: {
      contexts: AudioContext[];
      states: string[];
      starts: { gain: number; rms: number; ended: boolean }[];
      resumes: string[];
    };
  }
}

test.use({
  trace: 'off', screenshot: 'off', video: 'off',
  launchOptions: { args: ['--autoplay-policy=document-user-activation-required'], ignoreDefaultArgs: ['--mute-audio'] },
});

for (const restored of [true, false]) {
test(`Profile B task updates and chat sound in ${restored ? 'restored' : 'freshly signed-in'} Profile A at default volume`, async ({ browser, request }) => {
  const api = 'http://localhost:8080/api';
  const suffix = randomUUID().replaceAll('-', '').slice(0, 12);
  async function account(profile: string) {
    const username = `profile_${profile}_${suffix}`;
    const password = `Profiles!9${randomUUID()}`;
    const registration = await request.post(`${api}/auth/register`, {
      data: { username, password, email: `${username}@example.test`, firstName: 'Profile', lastName: profile },
    });
    await expect(registration).toBeOK();
    const user = await registration.json();
    const login = await request.post(`${api}/auth/login`, { data: { username, password } });
    await expect(login).toBeOK();
    const { token } = await login.json();
    return { user, username, password, token: token as string, headers: { Authorization: `Bearer ${token}` } };
  }
  const a = await account('A');
  const b = await account('B');
  const teamResponse = await request.post(`${api}/teams`, { headers: b.headers, data: { name: `Sound team ${suffix}`, description: 'Two-profile sound verification' } });
  await expect(teamResponse).toBeOK();
  const team = await teamResponse.json();
  await expect(await request.post(`${api}/teams/${team.id}/members/${a.user.id}`, { headers: b.headers })).toBeOK();
  const projectResponse = await request.post(`${api}/projects`, {
    headers: b.headers, data: { name: `Sound project ${suffix}`, description: 'Two-profile task update', teamId: team.id },
  });
  await expect(projectResponse).toBeOK();
  const project = await projectResponse.json();
  const taskTitle = `Existing task ${suffix}`;
  const taskResponse = await request.post(`${api}/tasks`, {
    headers: b.headers, data: { title: taskTitle, description: 'Update this existing task in Profile B', projectId: project.id, assignedUserId: b.user.id, priority: 'MEDIUM' },
  });
  await expect(taskResponse).toBeOK();
  const task = await taskResponse.json();
  const profileA = await browser.newContext({ baseURL: 'http://localhost:3000', storageState: restored ? {
    cookies: [], origins: [{ origin: 'http://localhost:3000', localStorage: [
      { name: 'token', value: a.token }, { name: 'user', value: JSON.stringify(a.user) },
    ] }],
  } : undefined });
  const profileB = await browser.newContext({ baseURL: 'http://localhost:3000' });
  await profileA.addInitScript(() => {
    window.taskSoundTrace = { contexts: [], states: [], starts: [], resumes: [] };
    const graphs = new Map<AudioContext, { gain: GainNode; analyser: AnalyserNode }>();
    const createGain = AudioContext.prototype.createGain;
    AudioContext.prototype.createGain = function () {
      const gain = createGain.call(this);
      const analyser = this.createAnalyser();
      analyser.fftSize = 2048;
      window.taskSoundTrace.contexts.push(this);
      window.taskSoundTrace.states.push(this.state);
      const connect = gain.connect.bind(gain) as (node: AudioNode) => AudioNode;
      Object.defineProperty(gain, 'connect', { value: (destination: AudioNode) => {
        if (destination === this.destination) {
          connect(analyser);
          analyser.connect(destination);
          return destination;
        }
        return connect(destination);
      } });
      graphs.set(this, { gain, analyser });
      return gain;
    };
    const resume = AudioContext.prototype.resume;
    AudioContext.prototype.resume = function () {
      window.taskSoundTrace.resumes.push(this.state);
      return resume.call(this);
    };
    const createSource = AudioContext.prototype.createBufferSource;
    AudioContext.prototype.createBufferSource = function () {
      const source = createSource.call(this);
      const start = source.start.bind(source);
      source.start = (...args) => {
        start(...args);
        const graph = graphs.get(this)!;
        const result = { gain: graph.gain.gain.value, rms: 0, ended: false };
        window.taskSoundTrace.starts.push(result);
        const data = new Float32Array(graph.analyser.fftSize);
        const timer = setInterval(() => {
          graph.analyser.getFloatTimeDomainData(data);
          result.rms = Math.max(result.rms, Math.sqrt(data.reduce((sum, sample) => sum + sample * sample, 0) / data.length));
        }, 10);
        source.addEventListener('ended', () => { clearInterval(timer); result.ended = true; });
      };
      return source;
    };
  });
  const pageA = await profileA.newPage();
  const pageB = await profileB.newPage();
  const inspection = await profileA.newCDPSession(pageA);
  const inspectA = async (expression: string) => {
    const result = await inspection.send('Runtime.evaluate', { expression, returnByValue: true, userGesture: false });
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.text);
    return result.result.value;
  };
  let subscribed!: () => void;
  const subscription = new Promise<void>(resolve => { subscribed = resolve; });
  const incoming: { type: string; id: number; content: string; senderId: number }[] = [];
  pageA.on('websocket', socket => {
    socket.on('framesent', frame => {
      if (String(frame.payload).includes('/user/queue/notifications')) subscribed();
    });
    socket.on('framereceived', frame => {
      const raw = String(frame.payload);
      if (!raw.startsWith('a[')) return;
      for (const message of JSON.parse(raw.slice(1))) {
        const body = message.split('\n\n')[1]?.replace(/\u0000$/, '');
        if (!body) continue;
        try {
          const event = JSON.parse(body);
          if (event.content && Number.isSafeInteger(event.id)) incoming.push(event);
        } catch {}
      }
    });
  });
  async function signIn(page: typeof pageA, user: typeof a) {
    await page.goto('/login');
    await page.getByPlaceholder('Enter your username').fill(user.username);
    await page.getByPlaceholder('Enter your password').fill(user.password);
    await page.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(page.getByRole('banner')).toBeVisible();
    await expect(page).toHaveURL(/\/dashboard$/);
  }
  try {
    if (restored) await pageA.goto('/dashboard');
    else await signIn(pageA, a);
    await subscription;
    expect(await inspectA('localStorage.getItem("sound")')).toBeNull();
    console.log(JSON.stringify({ beforeProfileB: await inspectA('({ active: navigator.userActivation.isActive, everActive: navigator.userActivation.hasBeenActive })') }));
    await signIn(pageB, b);
    await pageB.goto('/tasks');
    await expect(pageB.getByRole('heading', { name: taskTitle, exact: true })).toBeVisible();
    const updated = pageB.waitForResponse(response => response.url().endsWith(`/api/tasks/${task.id}`) && response.request().method() === 'PUT');
    await pageB.getByRole('button', { name: 'Start', exact: true }).click();
    expect((await updated).ok()).toBe(true);
    await expect.poll(() => incoming.filter(event => event.type === 'TASK_UPDATED').length).toBe(1);
    let coldArrival;
    const initialPlaybackCount = restored ? 0 : 1;
    if (restored) {
      await expect.poll(async () => inspectA(`!!document.querySelector('[aria-label="Enable notification sounds"]')`)).toBe(true);
      coldArrival = await inspectA('({ states: taskSoundTrace.states, resumes: taskSoundTrace.resumes, starts: taskSoundTrace.starts, currentStates: taskSoundTrace.contexts.map(context => context.state), activation: { active: navigator.userActivation.isActive, everActive: navigator.userActivation.hasBeenActive } })');
      expect(coldArrival.currentStates).toEqual(['suspended']);
      expect(coldArrival.starts).toHaveLength(0);
      expect(coldArrival.activation.everActive).toBe(false);
      await pageA.bringToFront();
      await pageA.getByRole('button', { name: 'Enable notification sounds' }).click();
      await expect.poll(async () => inspectA('taskSoundTrace.contexts.every(context => context.state === "running")')).toBe(true);
      expect(await inspectA('taskSoundTrace.starts.length')).toBe(0);
    } else {
      await expect.poll(async () => inspectA('taskSoundTrace.starts.filter(start => start.ended && start.rms > 0.01).length')).toBe(1);
      expect(await inspectA(`!!document.querySelector('[aria-label="Enable notification sounds"]')`)).toBe(false);
    }
    await pageB.bringToFront();
    const secondUpdate = pageB.waitForResponse(response => response.url().endsWith(`/api/tasks/${task.id}`) && response.request().method() === 'PUT');
    await pageB.getByRole('button', { name: 'Start', exact: true }).click();
    expect((await secondUpdate).ok()).toBe(true);
    await expect.poll(() => incoming.filter(event => event.type === 'TASK_UPDATED').length).toBe(2);
    await expect.poll(async () => inspectA('taskSoundTrace.starts.filter(start => start.ended && start.rms > 0.01).length')).toBe(initialPlaybackCount + 1);
    expect(await inspectA('taskSoundTrace.starts[0].gain')).toBeCloseTo(0.7);
    await pageA.bringToFront();
    await pageA.getByRole('banner').getByRole('button', { name: 'Notifications', exact: true }).click();
    await expect(pageA.getByText(`Profile updated task: ${taskTitle} in project: ${project.name}`, { exact: true }).first()).toBeVisible();
    await pageB.bringToFront();
    await pageB.goto('/team');
    const member = pageB.locator('div.rounded-lg.border').filter({ has: pageB.getByRole('heading', { name: 'Profile A', exact: true }) });
    await member.getByRole('button', { name: 'Message', exact: true }).click();
    await pageB.getByPlaceholder('Type your message...').fill(`Default volume chat ${suffix}`);
    await pageB.getByPlaceholder('Type your message...').press('Enter');
    await expect.poll(() => incoming.filter(event => event.type === 'NOTIFICATION').length).toBe(1);
    await expect.poll(async () => inspectA('taskSoundTrace.starts.filter(start => start.ended && start.rms > 0.01).length')).toBe(initialPlaybackCount + 2);
    expect(await inspectA('taskSoundTrace.starts[1].gain')).toBeCloseTo(0.7);
    expect(await inspectA('localStorage.getItem("sound")')).toBeNull();
    await pageA.bringToFront();
    await expect(pageA.getByText(`New message from ${b.username}`, { exact: true })).toBeVisible();
    console.log(JSON.stringify({ coldArrival, verifiedTypes: ['TASK_UPDATED', 'NOTIFICATION'], soundStorage: await inspectA('localStorage.getItem("sound")'), playback: await inspectA('taskSoundTrace.starts') }));
  } finally {
    await profileA.close();
    await profileB.close();
    await request.delete(`${api}/projects/${project.id}`, { headers: b.headers });
    await request.delete(`${api}/teams/${team.id}`, { headers: b.headers });
  }
});
}
