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
  let token = authenticated ? 'initial-token' : null;
  const clients = [];
  const connections = [];
  const timers = new Map();
  let nextTimer = 0;
  let rendering;
  const microtasks = [];
  const context = {
    exports: {},
    queueMicrotask(callback) { microtasks.push(callback); },
    window: { location: { hostname: 'test.example' } },
    localStorage: { getItem: () => token },
    console: { error() {}, warn() {}, log() {} },
    setTimeout(callback) { timers.set(++nextTimer, callback); return nextTimer; },
    clearTimeout(id) { timers.delete(id); },
    require(name) {
      if (name === 'react') return {
        useState(initial) {
          const index = rendering.index++;
          const slots = rendering.slots;
          if (!(index in slots)) slots[index] = initial;
          return [slots[index], next => { slots[index] = typeof next === 'function' ? next(slots[index]) : next; }];
        },
        useRef(value) {
          const index = rendering.index++;
          return rendering.slots[index] ??= { current: value };
        },
        useCallback(callback) { rendering.index++; return callback; },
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
      if (name === './useAuth') return { useAuth: () => ({ user: authenticated ? { id: 1, username: 'test-user' } : null }) };
      if (name === '../api/chat') return { chatApi: {} };
      if (name === '../api/presence') return {
        connectPresence(client) { connections.push(client); },
        disconnectPresence() {},
      };
      if (name === 'sockjs-client') return function SockJS() {};
      if (name === '@stomp/stompjs') return { Client: class {
        constructor(config) { Object.assign(this, config); this.active = false; this.connected = false; this.deactivations = 0; this.subscriptions = []; clients.push(this); }
        activate() { this.active = true; this.beforeConnect(); }
        deactivate() { this.deactivations += 1; this.active = false; this.connected = false; return Promise.resolve(); }
        subscribe(destination) { this.subscriptions.push(destination); return { unsubscribe() {} }; }
        publish() {}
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
    clients, connections, timers,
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
  for (const destination of ['/user/1/queue/messages', '/user/1/queue/typing', '/user/1/queue/read']) {
    assert.equal(client.subscriptions.filter(value => value === destination).length, 1);
  }
  client.connected = false;
  client.onWebSocketClose();
  client.completeConnection();
  for (const destination of ['/user/1/queue/messages', '/user/1/queue/typing', '/user/1/queue/read']) {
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
