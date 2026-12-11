const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const tick = () => new Promise(resolve => setImmediate(resolve));
const plain = value => JSON.parse(JSON.stringify(value));
function load(file, imports = {}) {
  const context = { exports: {}, console: { error() {} }, require(name) {
    if (name in imports) return imports[name];
    throw Error(`Missing import: ${name}`);
  } };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
  }).outputText, context);
  return context.exports;
}
const model = load('utils/chatNotifications.ts');
const sound = load('utils/notificationSound.ts', {
  '../assets/projectflow-notification.wav?url': { __esModule: true, default: '/projectflow-notification.wav' },
  './chatNotifications': model,
});
const message = (id, senderId, read = false) => ({ id, senderId, receiverId: 1, senderName: `User ${senderId}`, timestamp: '2026-12-10T12:00:00', content: `Message ${id}`, read });
const persisted = (id, senderId, entityType = 'MESSAGE', entityId = id) => ({
  id, senderId, entityType, entityId, type: entityType === 'MESSAGE' ? 'MESSAGE' : `${entityType}_UPDATED`,
  content: 'Notification', createdAt: '2026-12-10T12:00:00', read: false,
});

test('content-free control events replace their separate authoritative counts without creating alerts', () => {
  let state = model.notificationSnapshot([persisted(10, 7, 'TASK')], [message(1, 7), message(2, 8)], 1, 2);
  state = model.receiveNotification(state, { type: 'UNREAD_COUNT', count: 8 }, 1);
  assert.equal(state.chatUnreadCount, 8);
  assert.equal(state.persistedUnreadCount, 1);
  state = model.receiveNotification(state, { type: 'UNREAD_COUNT_UPDATE', unreadCount: 4 }, 1);
  assert.equal(state.chatUnreadCount, 8);
  assert.equal(state.persistedUnreadCount, 4);
  assert.equal(state.notifications.length, 3);
  assert.equal(model.notificationBadgeCount(state), 12);
  state = model.receiveNotification(state, { type: 'UNREAD_COUNT', count: 0 }, 1);
  assert.equal(model.notificationBadgeCount(state), 4);
});

test('conversation reads clear only that peer unread MESSAGE notifications and retain other badges', () => {
  const messages = [message(1, 7), message(2, 7), message(3, 8)];
  let state = model.notificationSnapshot([
    persisted(100, 7, 'MESSAGE', 1), persisted(101, 8, 'MESSAGE', 3),
    persisted(102, 7, 'TASK'), persisted(103, 9, 'PROJECT'),
  ], messages, 4, 3);
  assert.equal(model.notificationBadgeCount(state), 5);
  state = model.receiveNotification(state, { type: 'CONVERSATION_READ', senderId: 7, receiverId: 1, unreadCount: 0, timestamp: '2026-12-10T12:01:00' }, 1);
  assert.equal(state.chatUnreadCount, 1);
  assert.equal(state.persistedUnreadCount, 3);
  assert.equal(state.conversationUnreadCounts[7], 0);
  assert.equal(state.conversationUnreadCounts[8], 1);
  assert.equal(model.notificationBadgeCount(state), 3);
  for (const notification of state.notifications) {
    assert.equal(notification.read, notification.type === 'MESSAGE' && notification.senderId === 7);
  }
  const previous = state;
  state = model.receiveNotification(state, { type: 'CONVERSATION_READ', senderId: 8, receiverId: 999, unreadCount: 0 }, 1);
  assert.equal(state, previous);
  state = model.receiveNotification(state, { type: 'UNREAD_COUNT', count: 1 }, 1);
  state = model.receiveNotification(state, { type: 'UNREAD_COUNT_UPDATE', unreadCount: 3 }, 1);
  assert.equal(model.notificationBadgeCount(state), 3);
});

test('message ID and sender deduplication prevents alerts and persisted rows being counted twice', () => {
  let state = model.notificationSnapshot([persisted(100, 7, 'MESSAGE', 1)], [message(1, 7)], 1, 1);
  assert.equal(state.notifications.length, 1);
  assert.equal(model.notificationBadgeCount(state), 1);
  const notification = { ...message(1, 7), type: 'NOTIFICATION' };
  state = model.receiveNotification(state, notification, 1);
  state = model.receiveNotification(state, notification, 1);
  assert.equal(state.notifications.length, 1);
  assert.equal(state.notifications[0].source, 'notification');
  assert.equal(state.conversationUnreadCounts[7], 1);
  state = model.receiveNotification(state, { ...message(1, 8), type: 'NOTIFICATION' }, 1);
  assert.equal(state.notifications.length, 2);
  assert.equal(state.conversationUnreadCounts[8], 1);
  assert.equal(state.chatUnreadCount, 1);
});

test('read messages, another receiver, invalid counts, and delayed alerts after a conversation read cannot add unread badges', () => {
  let state = model.emptyNotifications();
  for (const event of [
    { ...message(1, 7, true), type: 'NOTIFICATION' },
    { ...message(2, 7), type: 'NOTIFICATION', receiverId: 999 },
    { type: 'UNREAD_COUNT', count: -1 }, { type: 'UNREAD_COUNT_UPDATE', unreadCount: '8' },
  ]) state = model.receiveNotification(state, event, 1);
  assert.equal(state.notifications.length, 0);
  assert.equal(model.notificationBadgeCount(state), 0);
  state = model.receiveNotification(state, { type: 'CONVERSATION_READ', senderId: 7, receiverId: 1, timestamp: '2026-12-10T12:01:00' }, 1);
  state = model.receiveNotification(state, { ...message(3, 7), type: 'NOTIFICATION' }, 1);
  assert.equal(state.notifications.length, 0);
  state = model.receiveNotification(state, { ...message(4, 7), type: 'NOTIFICATION', timestamp: '2026-12-10T12:02:00' }, 1);
  assert.equal(state.notifications.length, 1);
});

function hookFixture() {
  let user = { id: 1 };
  let connected = false;
  let version = 0;
  let chatCallbacks;
  let index = 0;
  let pending = [];
  const slots = [], effects = new Map(), requests = [], reads = [], sounds = [];
  const db = { notifications: [], messages: [], persistedCount: 0, chatCount: 0 };
  let deferredSnapshot = false;
  const deferred = [];
  const request = (name, value) => {
    requests.push(name);
    const snapshot = plain(value);
    if (deferredSnapshot) return new Promise(resolve => deferred.push(() => resolve({ data: snapshot })));
    return Promise.resolve({ data: snapshot });
  };
  const react = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = typeof initial === 'function' ? initial() : initial;
      return [slots[slot], next => slots[slot] = typeof next === 'function' ? next(slots[slot]) : next];
    },
    useRef(initial) { return slots[index++] ??= { current: initial }; },
    useCallback(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => value !== slots[slot].dependencies[i])) slots[slot] = { callback, dependencies };
      return slots[slot].callback;
    },
    useEffect(callback, dependencies) {
      const slot = index++;
      const previous = effects.get(slot);
      if (!previous || dependencies.some((value, i) => value !== previous.dependencies[i])) {
        const effect = { dependencies };
        pending.push(() => { previous?.cleanup?.(); effect.cleanup = callback(); });
        effects.set(slot, effect);
      }
    },
  };
  const markChat = async (id, peer) => {
    reads.push(['chat', id, peer]);
    for (const msg of db.messages) if (msg.senderId === peer && msg.receiverId === id) msg.read = true;
    for (const notification of db.notifications) if (notification.senderId === peer && notification.entityType === 'MESSAGE') notification.read = true;
    db.messages = db.messages.filter(msg => !msg.read);
    db.chatCount = db.messages.length;
    db.persistedCount = db.notifications.filter(item => !item.read).length;
  };
  const { useNotifications } = load('hooks/useNotifications.ts', {
    react,
    './useAuth': { useAuth: () => ({ user }) },
    './useChat': { useChat: options => { chatCallbacks = options; return { isConnected: connected, connectionVersion: version }; } },
    '../utils/chatNotifications': model,
    '../utils/notificationSound': {
      createNotificationSoundSession: id => sound.createNotificationSoundSession(id, {
        play: async () => { sounds.push(id); }, dispose() {},
      }),
    },
    '../api/chat': { chatApi: {
      getUnreadMessages: id => request(`messages:${id}`, db.messages),
      getUnreadCount: id => request(`chat-count:${id}`, db.chatCount),
      markAsRead: markChat,
    } },
    '../api/notifications': { notificationApi: {
      getNotifications: () => request('notifications', db.notifications),
      getUnreadCount: () => request('persisted-count', db.persistedCount),
      markAsRead: async id => { reads.push(['notification', id]); db.notifications.find(item => item.id === id).read = true; db.persistedCount--; },
      markAllAsRead: async () => { db.notifications.forEach(item => item.read = true); db.persistedCount = 0; },
      deleteAllNotifications: async () => { db.notifications = []; db.persistedCount = 0; },
    } },
  });
  return {
    db, requests, reads, sounds,
    render() { index = 0; pending = []; const result = useNotifications(); pending.forEach(effect => effect()); return result; },
    receive(event) { chatCallbacks.onNotification(event); },
    reconnect() { connected = true; version++; },
    setUser(next) { user = next; },
    deferSnapshot(value) { deferredSnapshot = value; },
    releaseSnapshot() { deferred.splice(0).forEach(resolve => resolve()); },
    unmount() { for (const effect of effects.values()) effect.cleanup?.(); },
    callbacks() { return chatCallbacks; },
  };
}

test('notification refresh and reconnect reconcile persisted alerts, unread messages, and both counts', async () => {
  const f = hookFixture();
  Object.assign(f.db, { notifications: [persisted(10, 7, 'TASK')], messages: [message(1, 8)], persistedCount: 1, chatCount: 1 });
  f.render(); await tick();
  let hook = f.render();
  assert.equal(hook.notifications.length, 2);
  assert.equal(hook.unreadCount, 2);
  assert.equal(f.callbacks().onMessageReceived, undefined);
  Object.assign(f.db, { messages: [], chatCount: 0 });
  f.reconnect(); f.render(); await tick(); hook = f.render();
  assert.equal(hook.notifications.length, 1);
  assert.equal(hook.unreadCount, 1);
  assert.ok(f.requests.filter(name => name === 'messages:1').length >= 2);
  assert.ok(f.requests.filter(name => name === 'chat-count:1').length >= 2);
  f.unmount();
});

test('a stale HTTP snapshot cannot resurrect alerts cleared by a live conversation event', async () => {
  const f = hookFixture();
  Object.assign(f.db, { messages: [message(1, 7)], chatCount: 1 });
  f.deferSnapshot(true); f.render();
  f.receive({ type: 'CONVERSATION_READ', senderId: 7, receiverId: 1, unreadCount: 0 });
  f.receive({ type: 'UNREAD_COUNT', count: 0 });
  Object.assign(f.db, { messages: [], chatCount: 0 });
  f.deferSnapshot(false); f.releaseSnapshot(); await tick();
  const hook = f.render();
  assert.equal(hook.notifications.length, 0);
  assert.equal(hook.unreadCount, 0);
  assert.equal(f.requests.filter(name => name === 'messages:1').length, 2);
  f.unmount();
});

test('marking a chat alert read clears its conversation, preserves unrelated notifications, and reconciles badges', async () => {
  const f = hookFixture();
  Object.assign(f.db, { notifications: [persisted(10, 7, 'TASK')], messages: [message(1, 7), message(2, 7), message(3, 8)], persistedCount: 1, chatCount: 3 });
  f.render(); await tick();
  let hook = f.render();
  await hook.markNotificationAsRead(hook.notifications.find(item => item.type === 'MESSAGE' && item.senderId === 7));
  hook = f.render();
  assert.deepEqual(f.reads, [['chat', 1, 7]]);
  assert.equal(hook.unreadCount, 2);
  assert.ok(hook.notifications.some(item => item.type === 'TASK_UPDATED' && !item.read));
  assert.ok(hook.notifications.some(item => item.senderId === 8 && !item.read));
  f.unmount();
});

test('mark all read and clear all use authenticated endpoints and do not leave unread chat badges', async () => {
  for (const operation of ['markAllAsRead', 'clearAllNotifications']) {
    const f = hookFixture();
    Object.assign(f.db, { notifications: [persisted(10, 7, 'PROJECT')], messages: [message(1, 7), message(2, 7), message(3, 8)], persistedCount: 1, chatCount: 3 });
    f.render(); await tick();
    await f.render()[operation]();
    const hook = f.render();
    assert.equal(hook.unreadCount, 0);
    assert.equal(f.reads.filter(call => call[1] === 1 && call[2] === 7).length, 1);
    assert.equal(f.reads.filter(call => call[1] === 1 && call[2] === 8).length, 1);
    if (operation === 'clearAllNotifications') assert.equal(hook.notifications.length, 0);
    f.unmount();
  }
});

test('late snapshots from the previous authenticated user cannot populate the next user session', async () => {
  const f = hookFixture();
  Object.assign(f.db, { messages: [message(1, 7)], chatCount: 1 });
  f.deferSnapshot(true); f.render();
  f.setUser({ id: 2 });
  Object.assign(f.db, { messages: [], chatCount: 0 });
  f.deferSnapshot(false); f.render();
  f.releaseSnapshot(); await tick();
  const hook = f.render();
  assert.equal(hook.notifications.length, 0);
  assert.equal(hook.unreadCount, 0);
  assert.ok(f.requests.includes('messages:2'));
  f.unmount();
});

test('only new live incoming alerts sound once; snapshots, duplicates and control events remain silent', async () => {
  const f = hookFixture();
  Object.assign(f.db, { messages: [message(1, 7)], chatCount: 1 });
  f.render(); await tick();
  assert.deepEqual(f.sounds, []);
  f.receive({ ...message(1, 7), type: 'NOTIFICATION' });
  assert.deepEqual(f.sounds, []);
  const incoming = { ...message(2, 7), type: 'NOTIFICATION' };
  f.receive(incoming);
  f.receive(incoming);
  f.receive(persisted(77, 7, 'MESSAGE', 2));
  f.receive({ type: 'UNREAD_COUNT', count: 2 });
  f.receive({ type: 'UNREAD_COUNT_UPDATE', unreadCount: 2 });
  f.receive({ ...message(3, 7, true), type: 'NOTIFICATION' });
  f.receive({ ...message(4, 7), type: 'NOTIFICATION', receiverId: 99 });
  f.receive({ ...message(5, 1), type: 'NOTIFICATION' });
  assert.deepEqual(f.sounds, [1]);
  f.receive(persisted(90, 8, 'TASK'));
  assert.deepEqual(f.sounds, [1, 1]);
  assert.ok(f.render().notifications.some(item => item.id === 90));
  f.reconnect(); f.render(); await tick();
  f.receive(incoming);
  assert.deepEqual(f.sounds, [1, 1]);
  f.receive({ type: 'CONVERSATION_READ', senderId: 7, receiverId: 1, timestamp: '2026-12-10T12:05:00' });
  f.receive({ ...message(6, 7), type: 'NOTIFICATION' });
  assert.deepEqual(f.sounds, [1, 1]);
  const staleCallback = f.callbacks();
  f.setUser({ id: 2 }); f.render(); await tick();
  staleCallback.onNotification({ ...message(9, 7), type: 'NOTIFICATION' });
  assert.deepEqual(f.sounds, [1, 1]);
  f.unmount();
});

test('team invitation bell events use the same sound path and duplicate suppression', async () => {
  const f = hookFixture();
  f.render(); await tick();
  const invitation = {
    id: 101, type: 'TEAM_INVITATION', entityType: 'TEAM', entityId: 7,
    senderId: 8, content: 'You were invited to a team', read: false,
    timestamp: '2026-12-11T12:00:00',
  };
  f.receive(invitation);
  f.receive(invitation);
  f.receive({ type: 'UNREAD_COUNT_UPDATE', unreadCount: 1 });
  assert.deepEqual(f.sounds, [1]);
  assert.ok(f.render().notifications.some(item => item.id === 101));
  f.unmount();
});
