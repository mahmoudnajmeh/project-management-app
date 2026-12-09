import { readUiPreference } from './uiPreferences';

export function isAppPage(value: string): boolean {
  if (!value.startsWith('/') || value.startsWith('//') || value.includes('\\')
    || Array.from(value).some(character => character.charCodeAt(0) < 32)) return false;
  try {
    const url = new URL(value, 'https://projectflow.invalid');
    return url.origin === 'https://projectflow.invalid'
      && /^\/(dashboard|projects(?:\/\d+(?:\/edit)?)?|tasks(?:\/\d+)?|profile|calendar|reports|settings|team)\/?$/.test(url.pathname);
  } catch {
    return false;
  }
}

export function getReturnPage(from?: unknown): string {
  if (typeof from === 'string' && isAppPage(from)) return from;
  if (from && typeof from === 'object' && 'pathname' in from && typeof from.pathname === 'string') {
    const search = 'search' in from && typeof from.search === 'string' ? from.search : '';
    const hash = 'hash' in from && typeof from.hash === 'string' ? from.hash : '';
    const page = from.pathname + search + hash;
    if (isAppPage(page)) return page;
  }
  return readUiPreference('navigation.lastPage', '/dashboard', isAppPage);
}
