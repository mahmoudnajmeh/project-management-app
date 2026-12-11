interface SavedInvitation {
  token: string;
  teamId: number;
  email: string;
  expiresAt: number;
}

const storageKey = 'pendingTeamInvitations';
let saved: SavedInvitation[] = [];
let linkError = '';

function parseToken(token: string): SavedInvitation | null {
  try {
    const parts = token.split('.');
    if (parts.length !== 3) return null;
    const encoded = parts[1].replace(/-/g, '+').replace(/_/g, '/');
    const bytes = Uint8Array.from(atob(encoded), character => character.charCodeAt(0));
    const claims = JSON.parse(new TextDecoder().decode(bytes));
    if (!Number.isSafeInteger(claims.teamId) || claims.teamId <= 0
      || typeof claims.sub !== 'string' || !claims.sub.trim()
      || typeof claims.exp !== 'number' || !Number.isFinite(claims.exp)) return null;
    return { token, teamId: claims.teamId, email: claims.sub, expiresAt: claims.exp * 1000 };
  } catch {
    return null;
  }
}

function persist() {
  try {
    if (saved.length) window.sessionStorage.setItem(storageKey, JSON.stringify(saved));
    else window.sessionStorage.removeItem(storageKey);
  } catch {}
}

function readSaved() {
  try {
    const stored = JSON.parse(window.sessionStorage.getItem(storageKey) || '[]');
    if (Array.isArray(stored)) {
      for (const item of stored) {
        const invitation = typeof item?.token === 'string' ? parseToken(item.token) : null;
        if (invitation && !saved.some(value => value.token === invitation.token)) saved.push(invitation);
      }
    }
  } catch {}
  saved = saved.filter(invitation => invitation.expiresAt > Date.now());
  persist();
  return saved;
}

export function captureTeamInvitation() {
  const url = new URL(window.location.href);
  if (url.pathname !== '/team' && url.pathname !== '/team/') return;
  const token = url.searchParams.get('invitation');
  if (token === null) return;
  const invitation = parseToken(token);
  readSaved();
  if (invitation && invitation.expiresAt > Date.now()) {
    saved = saved.filter(item => item.teamId !== invitation.teamId || item.email.toLowerCase() !== invitation.email.toLowerCase());
    saved.push(invitation);
    persist();
    linkError = '';
  } else {
    linkError = invitation ? 'This invitation has expired. Ask the team owner for a new invitation.'
      : 'This invitation link is invalid. Open the latest invitation email or ask the team owner for a new invitation.';
  }
  url.searchParams.delete('invitation');
  window.history.replaceState(window.history.state, '', url.pathname + url.search + url.hash);
}

export function getTeamInvitationToken(teamId: number, email: string): string | undefined {
  return readSaved().find(item => item.teamId === teamId && item.email.toLowerCase() === email.toLowerCase())?.token;
}

export function hasTeamInvitation(): boolean {
  return readSaved().length > 0;
}

export function clearTeamInvitation(teamId: number, email: string) {
  readSaved();
  saved = saved.filter(item => item.teamId !== teamId || item.email.toLowerCase() !== email.toLowerCase());
  persist();
}

export function getTeamInvitationLinkError(): string {
  return linkError;
}
