const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const source = fs.readFileSync(path.join(__dirname, '../src/api/presence.ts'), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText;

function fixture() {
  const timers = new Map();
  const errors = [];
  let token = 'test-token';
  let nextTimer = 0;
  const context = {
    exports: {},
    localStorage: { getItem: () => token },
    setInterval(callback, delay) {
      timers.set(++nextTimer, { callback, delay });
      return nextTimer;
    },
    clearInterval(id) { timers.delete(id); },
    console: { error: (...args) => errors.push(args) },
  };
  vm.runInNewContext(compiled, context);
  const frames = [];
  const handlers = [];
  let unsubscribed = 0;
  const client = {
    connected: true,
    subscribe(destination, callback) {
      frames.push({ command: 'SUBSCRIBE', destination });
      handlers.push(callback);
      return { unsubscribe() { unsubscribed += 1; } };
    },
    publish(frame) { frames.push({ command: 'SEND', ...frame }); },
  };
  let state = new Map();
  const stop = context.exports.subscribeToPresence(users => { state = users; });
  const emit = (type, revision, users, handler = handlers.at(-1)) => handler({ body: JSON.stringify({ type, revision, users }) });
  return {
    ...context.exports, client, frames, handlers, timers, errors, stop, emit,
    get state() { return state; },
    get unsubscribed() { return unsubscribed; },
    removeToken() { token = null; },
  };
}

const user = (userId, isOnline, lastActivity = '2026-11-18T09:00:00Z') => ({ userId, isOnline, lastActivity });

test('subscribes before requesting a snapshot on the supplied shared client', () => {
  const f = fixture();
  f.connectPresence(f.client);
  assert.deepEqual(f.frames.map(frame => [frame.command, frame.destination]), [
    ['SUBSCRIBE', '/user/queue/presence'], ['SEND', '/app/presence.snapshot'],
  ]);
  assert.equal(f.frames[1].body, '{}');
});

test('buffers and sorts updates until the snapshot, discarding older revisions', () => {
  const f = fixture();
  f.connectPresence(f.client);
  f.emit('UPDATE', 15, [user(7, false, 'newest')]);
  f.emit('UPDATE', 13, [user(7, true, 'newer'), user(8, true)]);
  f.emit('UPDATE', 11, [user(9, true)]);
  assert.equal(f.state.size, 0);
  f.emit('SNAPSHOT', 12, [user(7, true, 'snapshot')]);
  assert.equal(f.state.get(7).isOnline, false);
  assert.equal(f.state.get(7).lastActivity, 'newest');
  assert.equal(f.state.get(8).isOnline, true);
  assert.equal(f.state.has(9), false);
});

test('merges by user ID and ignores duplicate and out-of-order updates', () => {
  const f = fixture();
  f.connectPresence(f.client);
  f.emit('SNAPSHOT', 12, [user(7, true), user(8, false)]);
  f.emit('UPDATE', 14, [user(7, false, null)]);
  f.emit('UPDATE', 13, [user(7, true)]);
  f.emit('UPDATE', 14, [user(8, true)]);
  assert.equal(f.state.get(7).isOnline, false);
  assert.equal(f.state.get(7).lastActivity, null);
  assert.equal(f.state.get(8).isOnline, false);
});

test('a newer snapshot replaces rather than merges presence state', () => {
  const f = fixture();
  f.connectPresence(f.client);
  f.emit('SNAPSHOT', 12, [user(7, true), user(8, true)]);
  f.emit('SNAPSHOT', 15, [user(8, false)]);
  assert.equal(f.state.has(7), false);
  assert.equal(f.state.get(8).isOnline, false);
  f.emit('SNAPSHOT', 13, [user(7, true)]);
  assert.equal(f.state.has(7), false);
});

test('reconnect resets revisions and buffers, including for the same client object', () => {
  const f = fixture();
  f.connectPresence(f.client);
  f.emit('SNAPSHOT', 100, [user(7, true)]);
  const oldHandler = f.handlers[0];
  f.client.connected = false;
  f.disconnectPresence(f.client);
  f.client.connected = true;
  f.connectPresence(f.client);
  f.emit('UPDATE', 2, [user(7, false, 'reconnected')]);
  f.emit('SNAPSHOT', 999, [user(8, true)], oldHandler);
  assert.equal(f.state.size, 0);
  f.emit('SNAPSHOT', 1, [user(7, true)]);
  assert.equal(f.state.get(7).lastActivity, 'reconnected');
  assert.equal(f.state.has(8), false);
  assert.equal(f.frames.filter(frame => frame.command === 'SUBSCRIBE').length, 2);
  assert.equal(f.timers.size, 1);
});

test('uses one 30-second heartbeat with an empty JSON body and skips missing authentication', () => {
  const f = fixture();
  f.connectPresence(f.client);
  const timer = [...f.timers.values()][0];
  assert.equal(timer.delay, 30000);
  timer.callback();
  assert.equal(f.frames.at(-1).destination, '/app/heartbeat');
  assert.equal(f.frames.at(-1).body, '{}');
  const sent = f.frames.length;
  f.removeToken();
  timer.callback();
  assert.equal(f.frames.length, sent);
  f.disconnectPresence(f.client);
  assert.equal(f.timers.size, 0);
});

test('shares a subscription, removes listeners, and unsubscribes only after the final listener', () => {
  const f = fixture();
  f.connectPresence(f.client);
  let otherState;
  const stopOther = f.subscribeToPresence(users => { otherState = users; });
  assert.equal(f.handlers.length, 1);
  f.stop();
  assert.equal(f.unsubscribed, 0);
  f.emit('SNAPSHOT', 12, [user(7, true)]);
  assert.equal(f.state.size, 0);
  assert.equal(otherState.get(7).isOnline, true);
  stopOther();
  assert.equal(f.unsubscribed, 1);
  f.subscribeToPresence(() => {});
  assert.equal(f.handlers.length, 2);
});

test('late subscribers receive cached state and stale client closures cannot reset a new connection', () => {
  const f = fixture();
  f.connectPresence(f.client);
  f.emit('SNAPSHOT', 12, [user(7, true)]);
  let cached;
  f.subscribeToPresence(users => { cached = users; });
  assert.equal(cached.get(7).isOnline, true);
  const replacement = { ...f.client };
  f.connectPresence(replacement);
  f.emit('SNAPSHOT', 1, [user(8, true)]);
  f.disconnectPresence(f.client);
  assert.equal(f.state.get(8).isOnline, true);
});

test('malformed frames do not change valid presence state', () => {
  const f = fixture();
  f.connectPresence(f.client);
  f.emit('SNAPSHOT', 12, [user(7, true)]);
  f.handlers[0]({ body: '<html>not JSON</html>' });
  f.emit('UPDATE', 13, [{ userId: 7, isOnline: 'false', lastActivity: 'unchanged' }]);
  assert.equal(f.state.get(7).isOnline, true);
  assert.equal(f.errors.length, 2);
});

function chatFixture(authenticated = true) {
  let currentUser = authenticated ? { id: 1, username: 'test-user' } : null;
  let token = authenticated ? 'initial-token' : null;
  const clients = [];
  const connections = [];
  const timers = new Map();
  let nextTimer = 0;
  const intervals = new Map();
  const windowListeners = new Map();
  const documentListeners = new Map();
  const historyRequests = [];
  let visible = true;
  let focused = true;
  let history = () => Promise.resolve({ data: [] });
  const listenerTarget = listeners => ({
    addEventListener(event, callback) { if (!listeners.has(event)) listeners.set(event, new Set()); listeners.get(event).add(callback); },
    removeEventListener(event, callback) { listeners.get(event)?.delete(callback); },
  });
  let rendering;
  const microtasks = [];
  const context = {
    exports: {},
    queueMicrotask(callback) { microtasks.push(callback); },
    window: { location: { hostname: 'test.example' }, ...listenerTarget(windowListeners) },
    document: { get visibilityState() { return visible ? 'visible' : 'hidden'; }, hasFocus: () => focused, ...listenerTarget(documentListeners) },
    localStorage: { getItem: () => token },
    console: { error() {}, warn() {}, log() {} },
    setTimeout(callback) { timers.set(++nextTimer, callback); return nextTimer; },
    clearTimeout(id) { timers.delete(id); },
    setInterval(callback, delay) { intervals.set(++nextTimer, { callback, delay }); return nextTimer; },
    clearInterval(id) { intervals.delete(id); },
    require(name) {
      if (name === 'react') return {
        useState(initial) {
          const index = rendering.index++;
          const slots = rendering.slots;
          if (!(index in slots)) slots[index] = typeof initial === 'function' ? initial() : initial;
          return [slots[index], next => { slots[index] = typeof next === 'function' ? next(slots[index]) : next; }];
        },
        useRef(value) {
          const index = rendering.index++;
          return rendering.slots[index] ??= { current: value };
        },
        useCallback(callback, dependencies) {
          const slot = rendering.index++;
          const previous = rendering.slots[slot];
          if (!previous || dependencies.some((value, i) => value !== previous.dependencies[i])) rendering.slots[slot] = { callback, dependencies };
          return rendering.slots[slot].callback;
        },
        useEffect(callback, dependencies) {
          const index = rendering.index++;
          const previous = rendering.effects.get(index);
          if (!previous || dependencies.some((value, i) => !Object.is(value, previous.dependencies[i]))) {
            const effect = { callback, dependencies };
            rendering.pending.push(() => {
              previous?.cleanup?.();
              effect.cleanup = callback();
            });
            rendering.effects.set(index, effect);
          }
        },
      };
      if (name === './useAuth') return { useAuth: () => ({ user: currentUser ? { ...currentUser } : null }) };
      if (name === '../api/chat') return { chatApi: { getConversation: (...args) => { historyRequests.push(args); return history(...args); } } };
      if (name === '../api/presence') return {
        connectPresence(client) { connections.push(client); },
        disconnectPresence() {},
      };
      if (name === '@stomp/stompjs') return { Client: class {
        constructor(config) { Object.assign(this, config); this.active = false; this.connected = false; this.deactivations = 0; this.subscriptions = []; this.callbacks = new Map(); this.publications = []; clients.push(this); }
        activate() { this.active = true; this.beforeConnect(); }
        deactivate() { this.deactivations += 1; this.active = false; this.connected = false; return Promise.resolve(); }
        subscribe(destination, callback) { this.subscriptions.push(destination); this.callbacks.set(destination, callback); return { unsubscribe() {} }; }
        publish(frame) { this.publications.push({ ...frame, payload: JSON.parse(frame.body) }); }
        deliver(destination, payload) { this.callbacks.get(destination)?.({ body: typeof payload === 'string' ? payload : JSON.stringify(payload) }); }
        forceDisconnect() { this.connected = false; this.onWebSocketClose(); }
        completeConnection() { this.connected = true; this.onConnect(); }
      } };
      throw new Error('Unexpected import: ' + name);
    },
  };
  const hookSource = fs.readFileSync(path.join(__dirname, '../src/hooks/useChat.ts'), 'utf8');
  vm.runInNewContext(ts.transpileModule(hookSource, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
  }).outputText, context);
  return {
    clients, connections, timers, intervals, historyRequests,
    setUser(user) { currentUser = user; },
    setHistory(callback) { history = callback; },
    setForeground(nextVisible, nextFocused) { visible = nextVisible; focused = nextFocused; },
    dispatchWindow(event) { for (const listener of windowListeners.get(event) || []) listener(); },
    dispatchVisibility() { for (const listener of documentListeners.get('visibilitychange') || []) listener(); },
    renew() { for (const interval of [...intervals.values()]) interval.callback(); },
    listenerCount() { return [...windowListeners.values(), ...documentListeners.values()].reduce((sum, listeners) => sum + listeners.size, 0); },
    setToken(value) { token = value; },
    flushCleanup() { while (microtasks.length) microtasks.shift()(); },
    mount(props) {
      const instance = { slots: [], effects: new Map(), index: 0, pending: [] };
      let hook;
      const render = () => {
        rendering = instance;
        instance.index = 0;
        instance.pending = [];
        hook = context.exports.useChat(props);
        for (const effect of instance.pending) effect();
      };
      render();
      return {
        get hook() { return hook; },
        rerender: render,
        setProps(next) { props = next; render(); },
        replayEffects() {
          for (const effect of instance.effects.values()) effect.cleanup?.();
          for (const effect of instance.effects.values()) effect.cleanup = effect.callback();
        },
        unmount() { for (const effect of instance.effects.values()) effect.cleanup?.(); },
      };
    },
  };
}

test('the shared hook does not connect before authentication', () => {
  const f = chatFixture(false);
  const consumer = f.mount();
  consumer.hook.connect();
  assert.equal(f.clients.length, 0);
  consumer.unmount();
});

test('overlapping chat consumers share one pending connection and clean up after the last consumer', () => {
  const f = chatFixture();
  const first = f.mount();
  const second = f.mount();
  first.hook.connect();
  second.hook.connect();
  assert.equal(f.clients.length, 1);
  const client = f.clients[0];
  assert.equal(client.brokerURL, 'ws://localhost:8080/ws/websocket');
  assert.equal(client.webSocketFactory, undefined);
  assert.equal(client.reconnectDelay, 5000);
  assert.equal(client.heartbeatIncoming, 10000);
  assert.equal(client.heartbeatOutgoing, 10000);
  client.completeConnection();
  assert.equal(f.connections.length, 1);
  first.unmount();
  assert.equal(client.deactivations, 0);
  client.connected = false;
  client.onWebSocketClose();
  client.completeConnection();
  assert.equal(f.connections.length, 2);
  second.unmount();
  f.flushCleanup();
  assert.equal(client.deactivations, 1);
  assert.equal(f.timers.size, 0);
});

test('each reconnect refreshes the CONNECT token and stops if credentials disappear', () => {
  const f = chatFixture();
  const consumer = f.mount();
  consumer.hook.connect();
  const client = f.clients[0];
  assert.equal(client.connectHeaders.Authorization, 'Bearer initial-token');
  f.setToken('refreshed-token');
  client.beforeConnect();
  assert.equal(client.connectHeaders.Authorization, 'Bearer refreshed-token');
  f.setToken(null);
  client.beforeConnect();
  assert.equal(client.active, false);
  consumer.unmount();
  consumer.hook.connect();
  assert.equal(f.clients.length, 1);
});


test('chat opened during a pending shared connection subscribes when it connects and reconnects', () => {
  const f = chatFixture();
  const header = f.mount();
  header.hook.connect();
  const chat = f.mount({ receiverId: 7 });
  chat.hook.connect();
  assert.equal(f.clients.length, 1);
  const client = f.clients[0];
  client.completeConnection();
  for (const destination of ['/user/queue/messages', '/user/queue/typing', '/user/queue/read']) {
    assert.equal(client.subscriptions.filter(value => value === destination).length, 1);
  }
  client.connected = false;
  client.onWebSocketClose();
  client.completeConnection();
  for (const destination of ['/user/queue/messages', '/user/queue/typing', '/user/queue/read']) {
    assert.equal(client.subscriptions.filter(value => value === destination).length, 2);
  }
  chat.unmount();
  header.unmount();
});


test('StrictMode effect replay preserves an in-flight shared connection', () => {
  const f = chatFixture();
  const consumer = f.mount();
  consumer.hook.connect();
  const client = f.clients[0];
  consumer.replayEffects();
  f.flushCleanup();
  assert.equal(client.deactivations, 0);
  consumer.hook.connect();
  assert.equal(f.clients.length, 1);
  client.completeConnection();
  assert.equal(f.connections.length, 1);
  consumer.unmount();
  f.flushCleanup();
  assert.equal(client.deactivations, 1);
});

test('new user objects for the same authenticated ID do not close an initializing connection', () => {
  const f = chatFixture();
  const consumer = f.mount();
  consumer.hook.connect();
  const client = f.clients[0];
  consumer.rerender();
  f.flushCleanup();
  assert.equal(client.deactivations, 0);
  assert.equal(f.clients.length, 1);
  client.completeConnection();
  consumer.unmount();
  f.flushCleanup();
  assert.equal(client.deactivations, 1);
});


const chatTick = () => new Promise(resolve => setImmediate(resolve));
const viewFrames = client => client.publications.filter(frame => frame.destination === '/app/chat.view').map(frame => frame.payload);
const chatMessage = (id, senderId, receiverId, read = false) => ({ id, type: 'CHAT', senderId, receiverId, content: `Message ${id}`, senderName: `User ${senderId}`, timestamp: '2026-12-10T12:00:00', read });

test('foreground chat views use the authenticated shared session and renew every 15 seconds', () => {
  const f = chatFixture();
  const header = f.mount(); header.hook.connect();
  const chat = f.mount({ receiverId: 7, conversationOpen: true });
  const client = f.clients[0]; client.completeConnection();
  assert.equal(f.clients.length, 1);
  assert.deepEqual(JSON.parse(JSON.stringify(viewFrames(client).at(-1))), { receiverId: 7, active: true });
  assert.equal(f.intervals.size, 1);
  assert.equal([...f.intervals.values()][0].delay, 15000);
  const before = viewFrames(client).length;
  f.renew(); f.renew();
  assert.equal(viewFrames(client).length, before + 2);
  for (const payload of viewFrames(client)) assert.deepEqual(Object.keys(payload).sort(), ['active', 'receiverId']);
  chat.unmount();
  assert.deepEqual(JSON.parse(JSON.stringify(viewFrames(client).at(-1))), { active: false });
  assert.equal(f.intervals.size, 0);
  header.unmount(); f.flushCleanup();
  assert.equal(f.listenerCount(), 0);
});

test('closed, hidden, and unfocused conversations never establish a foreground view', () => {
  for (const [open, visible, focused] of [[false, true, true], [true, false, true], [true, true, false]]) {
    const f = chatFixture(); f.setForeground(visible, focused);
    const chat = f.mount({ receiverId: 7, conversationOpen: open }); chat.hook.connect();
    const client = f.clients[0]; client.completeConnection();
    assert.equal(viewFrames(client).filter(frame => frame.active).length, 0);
    assert.equal(f.intervals.size, 0);
    client.deliver('/user/queue/messages', chatMessage(1, 7, 1));
    chat.hook.markAsRead();
    assert.equal(client.publications.filter(frame => frame.destination === '/app/chat.read').length, 0);
    chat.unmount(); f.flushCleanup();
  }
});

test('blur, visibility changes, page exit, and focus immediately publish current view state', () => {
  const f = chatFixture();
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection();
  f.setForeground(true, false); f.dispatchWindow('blur');
  assert.equal(viewFrames(client).at(-1).active, false);
  assert.equal(f.intervals.size, 0);
  f.setForeground(true, true); f.dispatchWindow('focus');
  assert.equal(viewFrames(client).at(-1).receiverId, 7);
  assert.equal(f.intervals.size, 1);
  f.setForeground(false, true); f.dispatchVisibility();
  assert.equal(viewFrames(client).at(-1).active, false);
  f.setForeground(true, true); f.dispatchVisibility();
  assert.equal(viewFrames(client).at(-1).active, true);
  f.dispatchWindow('pagehide');
  assert.equal(viewFrames(client).at(-1).active, false);
  assert.equal(f.intervals.size, 0);
  f.dispatchWindow('pageshow');
  assert.equal(viewFrames(client).at(-1).active, true);
  f.dispatchWindow('beforeunload');
  assert.equal(viewFrames(client).at(-1).active, false);
  chat.unmount(); f.flushCleanup();
});

test('switching conversations publishes only the new selected peer and closing immediately deactivates it', () => {
  const f = chatFixture();
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection();
  const before = viewFrames(client).length;
  chat.setProps({ receiverId: 8, conversationOpen: true });
  assert.equal(viewFrames(client).length, before + 1);
  assert.equal(viewFrames(client).at(-1).receiverId, 8);
  chat.setProps({ receiverId: 8, conversationOpen: false });
  assert.equal(viewFrames(client).at(-1).active, false);
  assert.equal(f.intervals.size, 0);
  chat.unmount(); f.flushCleanup();
});

test('header and closed chat consumers cannot overwrite another foreground view', () => {
  const f = chatFixture();
  const header = f.mount(); header.hook.connect();
  const selected = f.mount({ receiverId: 7, conversationOpen: true });
  const closed = f.mount({ receiverId: 8, conversationOpen: false });
  const client = f.clients[0]; client.completeConnection();
  const before = viewFrames(client).length;
  closed.unmount(); header.unmount();
  assert.equal(viewFrames(client).length, before);
  assert.equal(viewFrames(client).at(-1).receiverId, 7);
  const other = f.mount({ receiverId: 9, conversationOpen: true });
  assert.equal(viewFrames(client).at(-1).receiverId, 9);
  selected.unmount();
  assert.equal(viewFrames(client).at(-1).receiverId, 9);
  other.unmount(); f.flushCleanup();
  assert.equal(viewFrames(client).at(-1).active, false);
});

test('reconnect resubscribes privately, reloads history, and publishes the latest foreground state', async () => {
  const f = chatFixture();
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection(); await chatTick();
  const before = f.historyRequests.length;
  client.connected = false; client.onWebSocketClose();
  assert.equal(f.intervals.size, 0);
  chat.setProps({ receiverId: 8, conversationOpen: true });
  client.completeConnection(); await chatTick();
  for (const destination of ['/user/queue/messages', '/user/queue/read', '/user/queue/notifications']) {
    assert.equal(client.subscriptions.filter(value => value === destination).length, 2);
  }
  assert.equal(viewFrames(client).at(-1).receiverId, 8);
  assert.ok(f.historyRequests.length > before);
  assert.ok(f.historyRequests.every(request => request[0] === 1));
  chat.unmount(); f.flushCleanup();
});

test('automatic reads are gated by foreground and backend read messages do not need another acknowledgment', async () => {
  const f = chatFixture();
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection(); await chatTick();
  client.deliver('/user/queue/messages', chatMessage(1, 7, 1, true));
  assert.equal(client.publications.filter(frame => frame.destination === '/app/chat.read').length, 0);
  client.deliver('/user/queue/messages', chatMessage(2, 7, 1));
  assert.equal(client.publications.filter(frame => frame.destination === '/app/chat.read').length, 1);
  f.setForeground(false, false); f.dispatchVisibility();
  client.deliver('/user/queue/messages', chatMessage(3, 7, 1));
  chat.rerender();
  assert.equal(chat.hook.messages.find(message => message.id === 3).read, false);
  assert.equal(client.publications.filter(frame => frame.destination === '/app/chat.read').length, 1);
  f.setForeground(true, true); f.dispatchWindow('focus'); chat.rerender();
  assert.equal(chat.hook.messages.find(message => message.id === 3).read, true);
  chat.unmount(); f.flushCleanup();
});

test('read receipts mark outgoing messages to the reader without changing reverse or other conversations', async () => {
  const f = chatFixture(); f.setForeground(false, false);
  f.setHistory(() => Promise.resolve({ data: [chatMessage(1, 1, 7), chatMessage(2, 7, 1), chatMessage(3, 1, 8)] }));
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection(); await chatTick();
  client.deliver('/user/queue/read', { type: 'READ_RECEIPT', senderId: 7, receiverId: 1, read: true, timestamp: '2026-12-10T12:01:00' });
  chat.rerender();
  assert.equal(chat.hook.messages.find(message => message.id === 1).read, true);
  assert.equal(chat.hook.messages.find(message => message.id === 2).read, false);
  assert.equal(chat.hook.messages.find(message => message.id === 3).read, false);
  client.deliver('/user/queue/notifications', { type: 'CONVERSATION_READ', senderId: 7, receiverId: 1, unreadCount: 0 });
  chat.rerender();
  assert.equal(chat.hook.messages.find(message => message.id === 2).read, true);
  chat.unmount(); f.flushCleanup();
});

test('history responses cannot replace a newer conversation or undo receipts received during loading', async () => {
  const f = chatFixture(); f.setForeground(false, false);
  const requests = [];
  f.setHistory((user, peer) => new Promise(resolve => requests.push({ peer, resolve })));
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection();
  chat.setProps({ receiverId: 8, conversationOpen: true });
  client.deliver('/user/queue/read', { type: 'READ_RECEIPT', senderId: 8, receiverId: 1, read: true, timestamp: '2026-12-10T12:01:00' });
  requests.find(request => request.peer === 8).resolve({ data: [chatMessage(3, 1, 8)] });
  for (const request of requests.filter(request => request.peer === 7)) request.resolve({ data: [chatMessage(1, 7, 1)] });
  await chatTick(); chat.rerender();
  assert.equal(chat.hook.messages.length, 1);
  assert.equal(chat.hook.messages[0].id, 3);
  assert.equal(chat.hook.messages[0].read, true);
  chat.unmount(); f.flushCleanup();
});

test('shared queue callbacks follow current consumers and do not duplicate identical server messages', async () => {
  const f = chatFixture();
  const old = [], latest = [];
  const header = f.mount({ onNotification: message => old.push(message) }); header.hook.connect();
  const chat = f.mount({ receiverId: 7, conversationOpen: true });
  const client = f.clients[0]; client.completeConnection(); await chatTick();
  header.setProps({ onNotification: message => latest.push(message) });
  client.deliver('/user/queue/notifications', { type: 'UNREAD_COUNT', count: 2 });
  assert.equal(old.length, 0);
  assert.equal(latest.length, 1);
  client.deliver('/user/queue/messages', chatMessage(1, 7, 1, true));
  client.deliver('/user/queue/messages', chatMessage(1, 7, 1, true));
  chat.rerender();
  assert.equal(chat.hook.messages.length, 1);
  chat.unmount();
  client.deliver('/user/queue/notifications', { type: 'UNREAD_COUNT', count: 3 });
  assert.equal(latest.length, 2);
  header.unmount(); f.flushCleanup();
});


test('two foreground participants exchange read messages without unread alerts and backgrounding restores unread behavior', async () => {
  const modelContext = { exports: {} };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/utils/chatNotifications.ts'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText, modelContext);
  const model = modelContext.exports;
  const alice = chatFixture(), bob = chatFixture();
  bob.setUser({ id: 2, username: 'Bob' });
  let aliceNotifications = model.emptyNotifications();
  let bobNotifications = model.notificationSnapshot([{ id: 99, type: 'TASK_UPDATED', entityType: 'TASK', content: 'Keep this task notification', read: false }], [], 1, 0);
  const aliceHeader = alice.mount({ onNotification: event => aliceNotifications = model.receiveNotification(aliceNotifications, event, 1) });
  const bobHeader = bob.mount({ onNotification: event => bobNotifications = model.receiveNotification(bobNotifications, event, 2) });
  const aliceChat = alice.mount({ receiverId: 2, conversationOpen: true });
  const bobChat = bob.mount({ receiverId: 1, conversationOpen: true });
  aliceHeader.hook.connect(); bobHeader.hook.connect();
  const clients = new Map([[1, alice.clients[0]], [2, bob.clients[0]]]);
  const viewing = new Map();
  const stored = [];
  const alerts = [];
  let clock = Date.parse('2026-12-10T12:00:00');
  const timestamp = () => new Date(clock += 1000).toISOString();
  const count = receiverId => stored.filter(message => message.receiverId === receiverId && !message.read).length;
  const emit = (userId, destination, event) => clients.get(userId).deliver(destination, event);
  const markRead = (reader, peer) => {
    for (const message of stored) if (message.receiverId === reader && message.senderId === peer) message.read = true;
    emit(reader, '/user/queue/notifications', { type: 'CONVERSATION_READ', senderId: peer, receiverId: reader, unreadCount: 0, timestamp: timestamp() });
    emit(reader, '/user/queue/notifications', { type: 'UNREAD_COUNT', count: count(reader) });
    emit(peer, '/user/queue/read', { type: 'READ_RECEIPT', senderId: reader, receiverId: peer, read: true, timestamp: timestamp() });
  };
  for (const [userId, client] of clients) {
    const publish = client.publish.bind(client);
    client.publish = frame => {
      publish(frame);
      const payload = JSON.parse(frame.body);
      if (frame.destination === '/app/chat.view') {
        if (payload.active) { viewing.set(userId, payload.receiverId); markRead(userId, payload.receiverId); }
        else viewing.delete(userId);
      }
      if (frame.destination === '/app/chat.read') markRead(userId, payload.receiverId);
      if (frame.destination === '/app/chat.send') {
        const response = { ...payload, id: stored.length + 1, timestamp: timestamp(), read: viewing.get(payload.receiverId) === userId };
        stored.push(response);
        setImmediate(() => {
          emit(payload.receiverId, '/user/queue/messages', response);
          if (response.read) emit(userId, '/user/queue/read', { type: 'READ_RECEIPT', senderId: payload.receiverId, receiverId: userId, read: true, timestamp: timestamp() });
          else {
            const alert = { ...response, type: 'NOTIFICATION' };
            alerts.push(alert);
            emit(payload.receiverId, '/user/queue/notifications', alert);
          }
          emit(payload.receiverId, '/user/queue/notifications', { type: 'UNREAD_COUNT', count: count(payload.receiverId) });
        });
      }
    };
  }
  alice.clients[0].completeConnection(); bob.clients[0].completeConnection(); await chatTick();
  await aliceChat.hook.sendMessage({ type: 'CHAT', content: 'Hello Bob', senderId: 1, senderName: 'Alice', receiverId: 2, read: false });
  await chatTick(); aliceChat.rerender(); bobChat.rerender();
  assert.equal(stored[0].read, true);
  assert.equal(alerts.length, 0);
  assert.equal(bobChat.hook.messages[0].read, true);
  assert.equal(aliceChat.hook.messages[0].read, true);
  assert.equal(aliceNotifications.chatUnreadCount, 0);
  assert.equal(bobNotifications.chatUnreadCount, 0);
  assert.equal(model.notificationBadgeCount(bobNotifications), 1);
  bob.setForeground(false, false); bob.dispatchVisibility();
  await aliceChat.hook.sendMessage({ type: 'CHAT', content: 'While you are away', senderId: 1, senderName: 'Alice', receiverId: 2, read: false });
  await chatTick(); bobChat.rerender();
  assert.equal(stored[1].read, false);
  assert.equal(alerts.length, 1);
  assert.equal(bobNotifications.chatUnreadCount, 1);
  assert.equal(model.notificationBadgeCount(bobNotifications), 2);
  bob.setForeground(true, true); bob.dispatchWindow('focus'); await chatTick(); bobChat.rerender();
  assert.equal(stored[1].read, true);
  assert.equal(bobNotifications.chatUnreadCount, 0);
  assert.equal(model.notificationBadgeCount(bobNotifications), 1);
  assert.equal(bobNotifications.notifications.find(notification => notification.id === 99).read, false);
  for (const consumer of [aliceHeader, aliceChat, bobHeader, bobChat]) consumer.unmount();
  alice.flushCleanup(); bob.flushCleanup();
});


test('regaining focus republishes the lease even if a background signal was lost', () => {
  const f = chatFixture();
  const chat = f.mount({ receiverId: 7, conversationOpen: true }); chat.hook.connect();
  const client = f.clients[0]; client.completeConnection();
  const before = viewFrames(client).length;
  f.dispatchWindow('focus');
  assert.equal(viewFrames(client).length, before + 1);
  assert.equal(viewFrames(client).at(-1).active, true);
  chat.unmount(); f.flushCleanup();
});
