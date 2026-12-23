import { randomUUID } from 'node:crypto';
import { Client } from '@stomp/stompjs';
import { test, expect } from '@playwright/test';

interface SoundMeasurement {
  volume: number;
  peak: number;
  rms: number;
  duration: number;
  ended: boolean;
}

declare global {
  interface Window {
    projectflowSoundMeasurements: SoundMeasurement[];
    projectflowSoundContexts: AudioContext[];
  }
}

test.use({ channel: 'chrome', trace: 'off', screenshot: 'off', video: 'off' });

test('real incoming notifications respect saved volume, mute and reload without sounding history', async ({ page, request }) => {
  const audioWarnings: string[] = [];
  page.on('console', message => {
    if (/AudioContext.*not allowed|autoplay/i.test(message.text())) audioWarnings.push(message.text());
  });
  const api = 'http://localhost:8080/api';
  const suffix = randomUUID().replaceAll('-', '').slice(0, 12);
  async function account(role: string) {
    const username = `sound_${role}_${suffix}`;
    const password = `Sound!9${randomUUID()}`;
    const registration = await request.post(`${api}/auth/register`, {
      data: { username, password, email: `${username}@example.test`, firstName: 'Sound', lastName: role },
    });
    await expect(registration).toBeOK();
    const login = await request.post(`${api}/auth/login`, { data: { username, password } });
    await expect(login).toBeOK();
    const { token } = await login.json();
    const profile = await request.get(`${api}/users/me`, { headers: { Authorization: `Bearer ${token}` } });
    await expect(profile).toBeOK();
    return { username, token: token as string, user: await profile.json() };
  }
  const receiver = await account('receiver');
  const sender = await account('sender');
  const existingPreferences = {
    emailNotifications: false, taskAssignments: true, taskComments: false,
    projectUpdates: true, teamInvites: true, weeklyDigest: false,
    desktopNotifications: false, mentionAlerts: true,
  };
  await page.addInitScript(({ token, user, preferences }) => {
    if (!localStorage.getItem('token')) {
      localStorage.setItem('token', token);
      localStorage.setItem('user', JSON.stringify(user));
      localStorage.setItem('notificationSettings', JSON.stringify(preferences));
    }
    window.projectflowSoundMeasurements = [];
    window.projectflowSoundContexts = [];
    const graphs = new Map<AudioContext, { gain: GainNode; analyser: AnalyserNode }>();
    const createGain = AudioContext.prototype.createGain;
    AudioContext.prototype.createGain = function () {
      const gain = createGain.call(this);
      const analyser = this.createAnalyser();
      analyser.fftSize = 2048;
      const connect = gain.connect.bind(gain) as (destination: AudioNode) => AudioNode;
      Object.defineProperty(gain, 'connect', { value: (destination: AudioNode) => {
        if (destination === this.destination) {
          connect(analyser);
          analyser.connect(destination);
          return destination;
        }
        return connect(destination);
      } });
      graphs.set(this, { gain, analyser });
      window.projectflowSoundContexts.push(this);
      return gain;
    };
    const createSource = AudioContext.prototype.createBufferSource;
    AudioContext.prototype.createBufferSource = function () {
      const source = createSource.call(this);
      const start = source.start.bind(source);
      source.start = (...args) => {
        start(...args);
        const graph = graphs.get(this);
        if (!graph) return;
        const result: SoundMeasurement = {
          volume: graph.gain.gain.value, peak: 0, rms: 0, duration: source.buffer?.duration ?? 0, ended: false,
        };
        window.projectflowSoundMeasurements.push(result);
        const samples = new Float32Array(graph.analyser.fftSize);
        const timer = setInterval(() => {
          graph.analyser.getFloatTimeDomainData(samples);
          let energy = 0;
          for (const sample of samples) {
            result.peak = Math.max(result.peak, Math.abs(sample));
            energy += sample * sample;
          }
          result.rms = Math.max(result.rms, Math.sqrt(energy / samples.length));
        }, 10);
        source.addEventListener('ended', () => { clearInterval(timer); result.ended = true; });
      };
      return source;
    };
  }, { token: receiver.token, user: receiver.user, preferences: existingPreferences });

  const subscribe = () => page.waitForEvent('websocket', socket => socket.url().includes('/ws/')).then(socket => new Promise<void>(resolve => {
    socket.on('framesent', frame => {
      if (String(frame.payload).includes('/user/queue/notifications')) resolve();
    });
  }));
  const subscribed = subscribe();
  await page.goto('/settings');
  await expect(page.getByRole('button', { name: 'Save Notification Settings' })).toBeVisible();
  await subscribed;
  const client = new Client({ brokerURL: 'ws://localhost:8080/ws/websocket', connectHeaders: { Authorization: `Bearer ${sender.token}` }, reconnectDelay: 0 });
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(Error('Sender WebSocket did not connect')), 10_000);
    client.onConnect = () => { clearTimeout(timer); resolve(); };
    client.onStompError = () => { clearTimeout(timer); reject(Error('Sender authentication failed')); };
    client.activate();
  });
  let sent = 0;
  let lastSent = 0;
  const count = () => page.evaluate(() => window.projectflowSoundMeasurements.length);
  async function send() {
    await new Promise(resolve => setTimeout(resolve, Math.max(0, 1100 - (Date.now() - lastSent))));
    lastSent = Date.now();
    sent++;
    client.publish({ destination: '/app/chat.send', body: JSON.stringify({
      type: 'CHAT', receiverId: receiver.user.id, content: `ProjectFlow sound verification ${sent}`, read: false,
    }) });
    await expect.poll(async () => Number(await page.getByRole('banner').getByRole('button', { name: 'Notifications', exact: true }).innerText())).toBe(sent);
  }
  async function measurement(index: number) {
    await expect.poll(async () => page.evaluate(i => window.projectflowSoundMeasurements[i]?.ended, index)).toBe(true);
    return page.evaluate(i => window.projectflowSoundMeasurements[i], index);
  }
  async function saveVolume(volume: number) {
    const slider = page.getByRole('slider', { name: 'Notification volume' });
    await slider.press('Home');
    for (let step = 0; step < volume; step++) await slider.press('ArrowRight');
    await page.getByRole('button', { name: 'Save Notification Settings' }).click();
    await expect.poll(async () => page.evaluate(() => JSON.parse(localStorage.getItem('sound') || '{}').volume)).toBe(volume);
  }
  try {
    await send();
    const audioRunning = await page.evaluate(() => window.projectflowSoundContexts.some(context => context.state === 'running'));
    if (audioRunning) await expect.poll(count).toBe(1);
    const initialCount = await count();
    if (initialCount) await measurement(0);
    await page.getByRole('heading', { name: 'Notification Sounds' }).click();
    await send();
    const normal = await measurement(initialCount);
    expect(normal.volume).toBeCloseTo(0.7);
    expect(normal.duration).toBeCloseTo(0.84);
    expect(normal.rms).toBeGreaterThan(0.01);
    await saveVolume(25);
    await send();
    const quiet = await measurement(initialCount + 1);
    expect(quiet.volume).toBeCloseTo(0.25);
    expect(quiet.rms / normal.rms).toBeGreaterThan(0.28);
    expect(quiet.rms / normal.rms).toBeLessThan(0.44);
    await page.evaluate(async () => {
      for (const context of window.projectflowSoundContexts) {
        if (context.state === 'running') await context.suspend();
      }
    });
    await send();
    expect(await count()).toBe(initialCount + 2);
    await page.getByRole('button', { name: 'Enable notification sounds' }).click();
    expect(await count()).toBe(initialCount + 2);
    await send();
    expect((await measurement(initialCount + 2)).rms).toBeGreaterThan(0.01);
    await page.getByRole('checkbox', { name: 'Play Sound' }).uncheck();
    await page.getByRole('button', { name: 'Save Notification Settings' }).click();
    await send();
    expect(await count()).toBe(initialCount + 3);
    const mutedSubscription = subscribe();
    await page.reload();
    await mutedSubscription;
    await expect(page.getByRole('checkbox', { name: 'Play Sound' })).not.toBeChecked();
    expect(await count()).toBe(0);
    await page.getByRole('checkbox', { name: 'Play Sound' }).check();
    await expect(page.getByRole('slider', { name: 'Notification volume' })).toHaveValue('25');
    await saveVolume(0);
    await send();
    expect(await count()).toBe(0);
    const resubscribed = subscribe();
    await page.reload();
    await resubscribed;
    await expect(page.getByRole('checkbox', { name: 'Play Sound' })).toBeChecked();
    await expect(page.getByRole('slider', { name: 'Notification volume' })).toHaveValue('0');
    await expect(page.getByRole('checkbox', { name: 'Email Notifications', exact: true })).not.toBeChecked();
    expect(await count()).toBe(0);
    await saveVolume(70);
    await expect.poll(async () => page.evaluate(() => window.projectflowSoundMeasurements.length)).toBe(0);
    await send();
    expect((await measurement(0)).rms).toBeGreaterThan(0.01);
    const savedPreferences = await page.evaluate(() => JSON.parse(localStorage.getItem('notificationSettings') || '{}'));
    expect(savedPreferences).toEqual(existingPreferences);
    expect(audioWarnings).toEqual([]);
    console.log(JSON.stringify({ realIncomingNotifications: sent, normalRms: normal.rms, quietRms: quiet.rms, ratio: quiet.rms / normal.rms, interactionResume: 'passed', mute: 'passed', zeroVolume: 'passed', reload: 'passed' }));
  } finally {
    await client.deactivate();
    await request.post(`${api}/chat/read/${receiver.user.id}/${sender.user.id}`, {
      headers: { Authorization: `Bearer ${receiver.token}` },
    });
  }
});
