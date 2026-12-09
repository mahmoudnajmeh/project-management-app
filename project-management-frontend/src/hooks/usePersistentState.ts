import { useCallback, useMemo, useState, useSyncExternalStore } from 'react';
import type { Dispatch, SetStateAction } from 'react';
import { decodePreference, getPreferenceSnapshot, readUiPreference, subscribeToPreference, writeUiPreference } from '../utils/uiPreferences';

export function usePersistentState<T>(key: string, initialValue: T | (() => T), validate?: (value: T) => boolean): [T, Dispatch<SetStateAction<T>>] {
  const [fallback] = useState(initialValue);
  const [validateValue] = useState(() => validate);
  const subscribe = useCallback((listener: () => void) => subscribeToPreference(key, listener), [key]);
  const getSnapshot = useCallback(() => getPreferenceSnapshot(key), [key]);
  const raw = useSyncExternalStore(subscribe, getSnapshot, () => null);
  const value = useMemo(() => decodePreference(raw, fallback, validateValue), [raw, fallback, validateValue]);
  const setValue = useCallback((update: SetStateAction<T>) => {
    const previous = readUiPreference(key, fallback, validateValue);
    const next = typeof update === 'function' ? (update as (value: T) => T)(previous) : update;
    writeUiPreference(key, next);
  }, [key, fallback, validateValue]);
  return [value, setValue];
}

export function usePersistentDate(key: string): [Date, Dispatch<SetStateAction<Date>>] {
  const [iso, setIso] = usePersistentState(key, () => new Date().toISOString(), value => Number.isFinite(Date.parse(value)));
  const date = useMemo(() => new Date(iso), [iso]);
  const setDate = useCallback((update: SetStateAction<Date>) => {
    setIso(previous => {
      const next = typeof update === 'function' ? update(new Date(previous)) : update;
      return Number.isFinite(next.getTime()) ? next.toISOString() : previous;
    });
  }, [setIso]);
  return [date, setDate];
}
