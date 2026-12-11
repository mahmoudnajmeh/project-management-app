import chimeUrl from '../assets/projectflow-notification.wav?url';
import {
  emptyNotifications, normalizeNotification, notificationKey, receiveNotification,
  type ChatNotification,
} from './chatNotifications';

export interface SoundSettings {
  enabled: boolean;
  volume: number;
}

const settingsEvent = 'projectflow:sound-settings';
const audioStateEvent = 'projectflow:notification-audio-state';
const defaults: SoundSettings = { enabled: true, volume: 70 };
let memorySettings: SoundSettings | undefined;
let applicationPlayer: ReturnType<typeof createNotificationSoundPlayer> | undefined;

export function readSoundSettings(): SoundSettings {
  if (memorySettings) return { ...memorySettings };
  try {
    const saved = JSON.parse(window.localStorage.getItem('sound') || '{}');
    return {
      enabled: typeof saved?.enabled === 'boolean' ? saved.enabled : defaults.enabled,
      volume: typeof saved?.volume === 'number' && Number.isFinite(saved.volume)
        && saved.volume >= 0 && saved.volume <= 100 ? saved.volume : defaults.volume,
    };
  } catch {
    return { ...defaults };
  }
}

export function saveSoundSettings(settings: SoundSettings) {
  memorySettings = { ...settings, volume: Math.max(0, Math.min(100, settings.volume)) };
  try {
    window.localStorage.setItem('sound', JSON.stringify(memorySettings));
    memorySettings = undefined;
  } catch {}
  window.dispatchEvent(new Event(settingsEvent));
}

/** Unlocks Web Audio on interaction and plays only the bundled ProjectFlow recording. */
export function createNotificationSoundPlayer() {
  let context: AudioContext | undefined;
  let gain: GainNode | undefined;
  let recording: Promise<AudioBuffer> | undefined;
  let disposed = false;
  let blocked = false;
  let generation = 0;
  const sources = new Set<AudioBufferSourceNode>();

  const setBlocked = (value: boolean) => {
    if (disposed || value === blocked) return;
    blocked = value;
    window.dispatchEvent(new Event(audioStateEvent));
  };

  const stop = () => {
    generation++;
    for (const source of sources) {
      try { source.stop(); } catch {}
      source.disconnect();
    }
    sources.clear();
  };

  const update = () => {
    const settings = readSoundSettings();
    if (gain) gain.gain.value = settings.enabled ? settings.volume / 100 : 0;
    if (!settings.enabled || settings.volume === 0) {
      stop();
      setBlocked(false);
    }
  };

  const prepare = () => {
    if (disposed) return;
    if (!context) {
      context = new window.AudioContext();
      gain = context.createGain();
      gain.connect(context.destination);
      update();
    }
    if (!recording) {
      const activeContext = context;
      recording = fetch(chimeUrl).then(response => {
        if (!response.ok) throw new Error('Notification sound unavailable');
        return response.arrayBuffer();
      }).then(bytes => activeContext.decodeAudioData(bytes));
      void recording.catch(() => { recording = undefined; });
    }
    return context;
  };

  const unlock = () => {
    try {
      const audio = prepare();
      if (!audio) return;
      if (audio.state === 'running') setBlocked(false);
      else void audio.resume().then(() => setBlocked(audio.state !== 'running')).catch(() => setBlocked(true));
    } catch {}
  };

  const handleStorage = (event: StorageEvent) => {
    if (event.key === null || event.key === 'sound') {
      memorySettings = undefined;
      update();
    }
  };

  const gestures = ['pointerdown', 'pointerup', 'click', 'keydown', 'touchend'];
  for (const name of gestures) window.addEventListener(name, unlock, { passive: true, capture: true });
  window.addEventListener(settingsEvent, update);
  window.addEventListener('storage', handleStorage);

  return {
    get blocked() { return blocked; },
    unlock,
    stop,
    async play() {
      try {
        const request = generation;
        const settings = readSoundSettings();
        if (disposed || !settings.enabled || settings.volume === 0) return;
        const audio = prepare();
        if (!audio) return;
        if (audio.state !== 'running') {
          let timeout: ReturnType<typeof setTimeout> | undefined;
          try {
            await Promise.race([
              audio.resume().catch(() => undefined),
              new Promise<void>(resolve => { timeout = setTimeout(resolve, 350); }),
            ]);
          } finally {
            if (timeout !== undefined) clearTimeout(timeout);
          }
          if (disposed || request !== generation) return;
          if (audio.state !== 'running') {
            setBlocked(true);
            return;
          }
        }
        setBlocked(false);
        const buffer = await recording;
        const currentSettings = readSoundSettings();
        if (disposed || request !== generation || !buffer || audio.state !== 'running' || !currentSettings.enabled || currentSettings.volume === 0) return;
        update();
        const source = audio.createBufferSource();
        source.buffer = buffer;
        source.connect(gain!);
        sources.add(source);
        source.onended = () => { sources.delete(source); source.disconnect(); };
        source.start();
      } catch {}
    },
    dispose() {
      disposed = true;
      for (const name of gestures) window.removeEventListener(name, unlock, true);
      window.removeEventListener(settingsEvent, update);
      window.removeEventListener('storage', handleStorage);
      stop();
      if (context) void context.close().catch(() => undefined);
    },
  };
}

/** Registers gesture handling before sign-in and preserves unlocked audio across route and user changes. */
export function initializeNotificationAudio() {
  return applicationPlayer ??= createNotificationSoundPlayer();
}

export function disposeNotificationAudio() {
  applicationPlayer?.dispose();
  applicationPlayer = undefined;
}

export const isNotificationAudioBlocked = () => applicationPlayer?.blocked ?? false;
export const enableNotificationAudio = () => initializeNotificationAudio().unlock();

export function subscribeToNotificationAudio(listener: () => void) {
  window.addEventListener(audioStateEvent, listener);
  return () => window.removeEventListener(audioStateEvent, listener);
}

function sessionPlayer() {
  const player = initializeNotificationAudio();
  return { play: () => player.play(), dispose: () => player.stop() };
}

/** Tracks live notification identities separately from React rendering and unread counts. */
export function createNotificationSoundSession(userId: number, player = sessionPlayer()) {
  const seen = new Set<string>();
  let state = emptyNotifications();
  return {
    userId,
    remember(notifications: ChatNotification[]) {
      for (const notification of notifications) seen.add(notificationKey(notification));
    },
    receive(event: any) {
      const next = receiveNotification(state, event, userId);
      state = next;
      if (['UNREAD_COUNT', 'UNREAD_COUNT_UPDATE', 'CONVERSATION_READ'].includes(event.type)
        || !event.content || !Number.isSafeInteger(event.id) || event.read === true
        || event.senderId === userId || (event.receiverId !== undefined && event.receiverId !== userId)) return;
      const notification = normalizeNotification(event, event.type === 'NOTIFICATION' ? 'chat' : 'notification');
      const key = notificationKey(notification);
      if (seen.has(key) || !next.notifications.some(item => notificationKey(item) === key && !item.read)) return;
      seen.add(key);
      void player.play();
    },
    dispose: () => player.dispose(),
  };
}
