import type { Client, StompSubscription } from '@stomp/stompjs';

export interface PresenceUser {
  userId: number;
  isOnline: boolean;
  lastActivity: string | null;
}

interface PresenceMessage {
  type: 'SNAPSHOT' | 'UPDATE';
  revision: number;
  users: PresenceUser[];
}

type PresenceListener = (users: ReadonlyMap<number, PresenceUser>) => void;

let client: Client | null = null;
let subscription: StompSubscription | null = null;
let heartbeat: ReturnType<typeof setInterval> | null = null;
let users = new Map<number, PresenceUser>();
let revision: number | null = null;
let buffered: PresenceMessage[] = [];
let generation = 0;
const listeners = new Set<PresenceListener>();

function notify() {
  for (const listener of listeners) listener(users);
}

function reset() {
  users = new Map();
  revision = null;
  buffered = [];
  notify();
}

function receive(body: string) {
  const message: PresenceMessage = JSON.parse(body);
  if (!message || !['SNAPSHOT', 'UPDATE'].includes(message.type)
    || !Number.isSafeInteger(message.revision) || message.revision < 0
    || !Array.isArray(message.users)
    || !message.users.every(user => user && Number.isSafeInteger(user.userId)
      && typeof user.isOnline === 'boolean'
      && (user.lastActivity === null || typeof user.lastActivity === 'string'))) {
    throw new Error('Invalid presence message');
  }

  if (message.type === 'UPDATE' && revision === null) {
    buffered.push(message);
    return;
  }
  if (revision !== null && message.revision <= revision) return;

  if (message.type === 'SNAPSHOT') {
    users = new Map(message.users.map(user => [user.userId, user]));
    revision = message.revision;
    const updates = buffered.sort((a, b) => a.revision - b.revision);
    buffered = [];
    for (const update of updates) {
      if (update.revision <= revision) continue;
      for (const user of update.users) users.set(user.userId, user);
      revision = update.revision;
    }
  } else {
    users = new Map(users);
    for (const user of message.users) users.set(user.userId, user);
    revision = message.revision;
  }
  notify();
}

function subscribe() {
  if (!client?.connected || subscription || listeners.size === 0) return;
  const connectedClient = client;
  const currentGeneration = ++generation;
  reset();
  subscription = client.subscribe('/user/queue/presence', message => {
    if (client !== connectedClient || generation !== currentGeneration) return;
    try {
      receive(message.body);
    } catch (error) {
      console.error('Failed to parse presence message:', error);
    }
  });
  client.publish({ destination: '/app/presence.snapshot', body: '{}' });
}

export function connectPresence(connectedClient: Client) {
  disconnectPresence();
  client = connectedClient;
  subscribe();
  heartbeat = setInterval(() => {
    if (client?.connected && localStorage.getItem('token')) {
      client.publish({ destination: '/app/heartbeat', body: '{}' });
    }
  }, 30000);
}

export function disconnectPresence(disconnectedClient?: Client) {
  if (disconnectedClient && disconnectedClient !== client) return;
  generation += 1;
  if (heartbeat) clearInterval(heartbeat);
  heartbeat = null;
  if (client?.connected) subscription?.unsubscribe();
  subscription = null;
  client = null;
  reset();
}

export function subscribeToPresence(listener: PresenceListener) {
  listeners.add(listener);
  listener(users);
  subscribe();
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) {
      generation += 1;
      if (client?.connected) subscription?.unsubscribe();
      subscription = null;
      reset();
    }
  };
}
