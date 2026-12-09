export const UI_STORAGE_PREFIX = 'projectflow.ui.v1:';

const listeners = new Map<string, Set<() => void>>();
const memoryValues = new Map<string, string>();

function matchesShape(value: unknown, fallback: unknown): boolean {
  if (fallback === null) return value === null;
  if (typeof value !== typeof fallback) return false;
  if (typeof value === 'number') return Number.isFinite(value);
  if (typeof fallback !== 'object') return true;
  if (!value || Array.isArray(value) !== Array.isArray(fallback)) return false;
  if (Array.isArray(fallback)) return Array.isArray(value);
  return Object.entries(fallback).every(([key, template]) => Object.hasOwn(value, key)
    && matchesShape((value as Record<string, unknown>)[key], template));
}

export function decodePreference<T>(raw: string | null, fallback: T, validate?: (value: T) => boolean, plainString = false): T {
  if (raw === null) return fallback;
  let value: unknown;
  try {
    value = JSON.parse(raw);
  } catch {
    if (!plainString || typeof fallback !== 'string') return fallback;
    value = raw;
  }
  return matchesShape(value, fallback) && (!validate || validate(value as T)) ? value as T : fallback;
}

export function getPreferenceSnapshot(key: string): string | null {
  if (memoryValues.has(key)) return memoryValues.get(key)!;
  try {
    return window.localStorage.getItem(UI_STORAGE_PREFIX + key);
  } catch {
    return null;
  }
}

export function readUiPreference<T>(key: string, fallback: T, validate?: (value: T) => boolean): T {
  return decodePreference(getPreferenceSnapshot(key), fallback, validate);
}

function notify(key: string) {
  for (const listener of listeners.get(key) ?? []) listener();
}

export function writeUiPreference<T>(key: string, value: T) {
  const raw = JSON.stringify(value);
  if (typeof raw !== 'string' || raw === getPreferenceSnapshot(key)) return;
  try {
    window.localStorage.setItem(UI_STORAGE_PREFIX + key, raw);
    memoryValues.delete(key);
  } catch {
    memoryValues.set(key, raw);
  }
  notify(key);
}

function handleStorage(event: StorageEvent) {
  if (event.key === null) {
    memoryValues.clear();
    for (const key of listeners.keys()) notify(key);
  } else if (event.key.startsWith(UI_STORAGE_PREFIX)) {
    const key = event.key.slice(UI_STORAGE_PREFIX.length);
    memoryValues.delete(key);
    notify(key);
  }
}

export function subscribeToPreference(key: string, listener: () => void) {
  if (listeners.size === 0) window.addEventListener('storage', handleStorage);
  const subscribers = listeners.get(key) ?? new Set();
  subscribers.add(listener);
  listeners.set(key, subscribers);
  return () => {
    subscribers.delete(listener);
    if (subscribers.size === 0) listeners.delete(key);
    if (listeners.size === 0) window.removeEventListener('storage', handleStorage);
  };
}

export function readSavedSetting<T>(key: string, fallback: T, validate?: (value: T) => boolean): T {
  try {
    return decodePreference(window.localStorage.getItem(key), fallback, validate, true);
  } catch {
    return fallback;
  }
}

export function oneOf(values: readonly string[]) {
  return (value: string) => values.includes(value);
}
