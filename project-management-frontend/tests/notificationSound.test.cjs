const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const { createHash } = require('node:crypto');
const { execFileSync } = require('node:child_process');
const os = require('node:os');
const ts = require('typescript');

function fixture(values = new Map()) {
  const listeners = new Map();
  const contexts = [];
  const started = [];
  let blocked = false;
  let activated = false;
  let fetched = 0;
  const window = {
    navigator: { userActivation: { isActive: false } },
    localStorage: {
      getItem: key => values.get(key) ?? null,
      setItem: (key, value) => values.set(key, value),
    },
    addEventListener(name, callback) {
      if (!listeners.has(name)) listeners.set(name, new Set());
      listeners.get(name).add(callback);
    },
    removeEventListener: (name, callback) => listeners.get(name)?.delete(callback),
    dispatchEvent: event => {
      for (const callback of listeners.get(event.type) ?? []) callback(event);
    },
    AudioContext: class {
      state = 'suspended';
      destination = {};
      gain = { gain: { value: 1 }, connect() {} };
      constructor() { assert.ok(activated, 'AudioContext creation must occur during a trusted interaction'); contexts.push(this); }
      createGain() { return this.gain; }
      resume() {
        assert.ok(activated, 'AudioContext resume must occur during a trusted interaction');
        if (blocked) return Promise.reject(Error('NotAllowedError'));
        this.state = 'running';
        return Promise.resolve();
      }
      close() { this.state = 'closed'; return Promise.resolve(); }
      decodeAudioData() { return Promise.resolve({ duration: 0.32 }); }
      createBufferSource() {
        const source = { connect() {}, disconnect() {}, stop() { source.stopped = true; }, start() { started.push(source); } };
        return source;
      }
    },
  };
  const load = () => {
    const context = {
      exports: {}, window, Event, setTimeout, clearTimeout,
      fetch: async url => { assert.equal(url, '/local-chime.wav'); fetched++; return { ok: true, arrayBuffer: async () => new ArrayBuffer(1) }; },
      require: name => {
        if (name.endsWith('.wav?url')) return { __esModule: true, default: '/local-chime.wav' };
        if (name === './chatNotifications') return {};
        throw Error(name);
      },
    };
    vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/utils/notificationSound.ts'), 'utf8'), {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
    }).outputText, context);
    return context.exports;
  };
  const gesture = (type = 'click', trusted = true, active = true) => {
    activated = trusted && active;
    window.navigator.userActivation.isActive = activated;
    window.dispatchEvent({ type, isTrusted: trusted });
    activated = false;
    window.navigator.userActivation.isActive = false;
  };
  return { sound: load(), load, window, values, contexts, started, listeners, gesture, block: value => { blocked = value; }, get fetched() { return fetched; } };
}

test('sound defaults to 70%, restores legacy preferences and preserves unrelated saved preferences', () => {
  const f = fixture();
  assert.equal(f.sound.readSoundSettings().volume, 70);
  assert.equal(f.sound.readSoundSettings().enabled, true);
  f.values.set('sound', '{"enabled":false,"volume":35}');
  f.values.set('notificationSettings', '{"emailNotifications":false}');
  assert.equal(f.sound.readSoundSettings().enabled, false);
  assert.equal(f.sound.readSoundSettings().volume, 35);
  f.sound.saveSoundSettings({ enabled: true, volume: 24 });
  assert.deepEqual(JSON.parse(f.values.get('sound')), { enabled: true, volume: 24 });
  assert.equal(f.values.get('notificationSettings'), '{"emailNotifications":false}');
  assert.equal(f.load().readSoundSettings().volume, 24);
  f.values.set('sound', '{"enabled":false}');
  assert.equal(f.sound.readSoundSettings().enabled, false);
  assert.equal(f.sound.readSoundSettings().volume, 70);
  for (const value of ['invalid', 'null', '{"volume":-1}', '{"volume":101}']) {
    f.values.set('sound', value);
    assert.equal(f.sound.readSoundSettings().volume, 70);
  }
});

test('local WAV playback unlocks on interaction, follows saved gain immediately and stops when muted', async () => {
  const f = fixture();
  const player = f.sound.createNotificationSoundPlayer();
  await player.play();
  assert.equal(f.started.length, 0);
  f.gesture();
  await player.play();
  assert.equal(f.started.length, 1);
  assert.equal(f.contexts[0].gain.gain.value, 0.7);
  assert.equal(f.fetched, 1);
  f.sound.saveSoundSettings({ enabled: true, volume: 25 });
  assert.equal(f.contexts[0].gain.gain.value, 0.25);
  await player.play();
  assert.equal(f.started.length, 2);
  f.sound.saveSoundSettings({ enabled: false, volume: 25 });
  assert.ok(f.started.every(source => source.stopped));
  await player.play();
  assert.equal(f.started.length, 2);
  f.sound.saveSoundSettings({ enabled: true, volume: 0 });
  await player.play();
  assert.equal(f.started.length, 2);
  f.values.set('sound', '{"enabled":true,"volume":42}');
  f.window.dispatchEvent({ type: 'storage', key: 'sound' });
  assert.equal(f.contexts[0].gain.gain.value, 0.42);
  await player.play();
  assert.equal(f.started.length, 3);
  player.dispose();
  await player.play();
  assert.equal(f.started.length, 3);
  assert.equal(f.contexts[0].state, 'closed');
  assert.ok([...f.listeners.values()].every(listeners => listeners.size === 0));
});

test('blocked audio is dropped without replay and a later gesture enables future notifications', async () => {
  const f = fixture();
  const player = f.sound.createNotificationSoundPlayer();
  f.block(true);
  f.gesture('keydown');
  await player.play();
  assert.equal(f.started.length, 0);
  f.block(false);
  f.gesture('keydown');
  assert.equal(f.started.length, 0);
  await player.play();
  assert.equal(f.started.length, 1);
  player.dispose();
});

test('unsupported audio and storage restrictions leave playback nonfatal and retain session preferences', async () => {
  const f = fixture();
  f.window.localStorage.setItem = () => { throw Error('Storage blocked'); };
  f.sound.saveSoundSettings({ enabled: false, volume: 18 });
  assert.equal(f.sound.readSoundSettings().enabled, false);
  assert.equal(f.sound.readSoundSettings().volume, 18);
  f.sound.saveSoundSettings({ enabled: true, volume: 70 });
  f.window.AudioContext = class { constructor() { throw Error('Audio unavailable'); } };
  const player = f.sound.createNotificationSoundPlayer();
  f.gesture();
  await assert.doesNotReject(() => player.play());
  player.dispose();
});

test('default audio unlocks on ordinary sign-in clicks and remains ready when a notification session stops', async () => {
  const f = fixture();
  const application = f.sound.initializeNotificationAudio();
  f.gesture();
  await application.play();
  assert.equal(f.started.length, 1);
  assert.equal(f.contexts[0].gain.gain.value, 0.7);
  application.stop();
  assert.equal(f.contexts[0].state, 'running');
  assert.equal(f.sound.initializeNotificationAudio(), application);
  f.contexts[0].state = 'suspended';
  await application.play();
  assert.equal(f.contexts[0].state, 'suspended');
  assert.equal(f.started.length, 1);
  f.gesture();
  assert.equal(f.contexts[0].state, 'running');
  assert.equal(f.started.length, 1);
  await application.play();
  assert.equal(f.started.length, 2);
  f.sound.disposeNotificationAudio();
});

test('a blocked default notification exposes unlock state, without queuing history for the next click', async () => {
  const f = fixture();
  const application = f.sound.initializeNotificationAudio();
  const changes = [];
  const unsubscribe = f.sound.subscribeToNotificationAudio(() => changes.push(f.sound.isNotificationAudioBlocked()));
  await application.play();
  assert.equal(f.sound.isNotificationAudioBlocked(), true);
  assert.equal(f.contexts.length, 0);
  assert.equal(f.fetched, 0);
  assert.equal(f.started.length, 0);
  f.gesture();
  await Promise.resolve();
  assert.equal(f.sound.isNotificationAudioBlocked(), false);
  assert.equal(f.started.length, 0);
  await application.play();
  assert.equal(f.started.length, 1);
  assert.deepEqual(changes, [true, false]);
  unsubscribe();
  f.sound.disposeNotificationAudio();
});

test('the bundled WAV matches the approved soft chime exactly and remains valid PCM', () => {
  const wav = fs.readFileSync(path.join(__dirname, '../src/assets/projectflow-notification.wav'));
  const approved = fs.readFileSync(path.join(__dirname, '../scripts/assets/ProjectFlow_Soft_Chime.wav'));
  assert.deepEqual(wav, approved);
  assert.equal(createHash('sha256').update(wav).digest('hex'), '2fde480494f4fd0d1bcb57807c29a1b855dff474d1da29a28acb939e05fc2a6d');
  assert.equal(wav.toString('ascii', 0, 4), 'RIFF');
  assert.equal(wav.toString('ascii', 8, 12), 'WAVE');
  assert.equal(wav.readUInt16LE(20), 1);
  assert.equal(wav.readUInt16LE(22), 1);
  assert.equal(wav.readUInt16LE(34), 16);
  const duration = wav.readUInt32LE(40) / wav.readUInt32LE(28);
  assert.equal(duration, 0.32);
  let peak = 0;
  for (let offset = 44; offset < wav.length; offset += 2) peak = Math.max(peak, Math.abs(wav.readInt16LE(offset)));
  assert.ok(peak > 10000 && peak < 25000);
  assert.equal(wav.readInt16LE(44), 0);
  assert.ok(Math.abs(wav.readInt16LE(wav.length - 2)) <= 1);
});

test('synthetic events and trusted events without activation cannot create or resume audio', async () => {
  const f = fixture();
  const player = f.sound.initializeNotificationAudio();
  await player.play();
  f.gesture('click', false);
  f.gesture('keydown', true, false);
  f.gesture('pointerdown');
  assert.equal(f.contexts.length, 0);
  assert.equal(f.fetched, 0);
  f.gesture('touchend');
  await player.play();
  assert.equal(f.contexts.length, 1);
  assert.equal(f.started.length, 1);
  f.contexts[0].state = 'suspended';
  f.gesture('click', false);
  await player.play();
  assert.equal(f.contexts[0].state, 'suspended');
  assert.equal(f.started.length, 1);
  f.sound.disposeNotificationAudio();
});

test('muted and zero-volume preferences do not initialize audio on gestures or incoming notifications', async () => {
  for (const settings of [{ enabled: false, volume: 70 }, { enabled: true, volume: 0 }]) {
    const f = fixture(new Map([['sound', JSON.stringify(settings)]]));
    const player = f.sound.initializeNotificationAudio();
    f.gesture();
    await player.play();
    assert.equal(f.contexts.length, 0);
    assert.equal(f.started.length, 0);
    assert.equal(f.sound.isNotificationAudioBlocked(), false);
    assert.deepEqual(JSON.parse(f.values.get('sound')), settings);
    f.sound.disposeNotificationAudio();
  }
});

test('regenerating the notification asset restores the exact approved WAV from any working directory', () => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'projectflow-approved-chime-'));
  try {
    fs.mkdirSync(path.join(directory, 'scripts/assets'), { recursive: true });
    fs.mkdirSync(path.join(directory, 'src/assets'), { recursive: true });
    fs.copyFileSync(path.join(__dirname, '../scripts/synthesize-notification.mjs'), path.join(directory, 'scripts/synthesize-notification.mjs'));
    fs.copyFileSync(path.join(__dirname, '../scripts/assets/ProjectFlow_Soft_Chime.wav'), path.join(directory, 'scripts/assets/ProjectFlow_Soft_Chime.wav'));
    const destination = path.join(directory, 'src/assets/projectflow-notification.wav');
    fs.writeFileSync(destination, 'outdated notification recording');
    execFileSync(process.execPath, [path.join(directory, 'scripts/synthesize-notification.mjs')], { cwd: os.tmpdir() });
    assert.deepEqual(fs.readFileSync(destination), fs.readFileSync(path.join(__dirname, '../scripts/assets/ProjectFlow_Soft_Chime.wav')));
  } finally {
    assert.equal(path.dirname(path.resolve(directory)), path.resolve(os.tmpdir()));
    fs.rmSync(directory, { recursive: true, force: true });
  }
});
