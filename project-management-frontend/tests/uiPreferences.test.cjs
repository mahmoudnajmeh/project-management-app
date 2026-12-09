const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function fixture() {
  const values = new Map();
  const events = new Set();
  let blocked = false;
  let writes = 0;
  const localStorage = {
    getItem(key) { if (blocked) throw Error('Storage unavailable'); return values.get(key) ?? null; },
    setItem(key, value) { if (blocked) throw Error('Storage unavailable'); writes += 1; values.set(key, value); },
  };
  const window = {
    localStorage,
    addEventListener(type, callback) { assert.equal(type, 'storage'); events.add(callback); },
    removeEventListener(type, callback) { assert.equal(type, 'storage'); events.delete(callback); },
  };
  const modules = {};
  let current;
  const same = (a, b) => a && a.length === b.length && a.every((value, i) => Object.is(value, b[i]));
  const hooks = {
    useState(initial) {
      const slot = current.index++;
      if (!(slot in current.slots)) current.slots[slot] = typeof initial === 'function' ? initial() : initial;
      return [current.slots[slot], () => {}];
    },
    useMemo(callback, dependencies) {
      const slot = current.index++;
      if (!same(current.slots[slot]?.dependencies, dependencies)) current.slots[slot] = { value: callback(), dependencies };
      return current.slots[slot].value;
    },
    useCallback(callback, dependencies) { return hooks.useMemo(() => callback, dependencies); },
    useSyncExternalStore(subscribe, snapshot) {
      const slot = current.index++;
      const previous = current.slots[slot];
      if (!previous || previous.subscribe !== subscribe) {
        previous?.cleanup();
        const instance = current;
        current.slots[slot] = { subscribe, cleanup: subscribe(() => { instance.notifications += 1; }) };
      }
      return snapshot();
    },
  };
  function load(file) {
    const context = {
      exports: {}, window, URL, Date,
      require(name) {
        if (name === 'react') return hooks;
        if (name.endsWith('/uiPreferences')) return modules.store;
        throw Error('Unexpected import: ' + name);
      },
    };
    const source = fs.readFileSync(path.join(__dirname, '../', file), 'utf8');
    vm.runInNewContext(ts.transpileModule(source, {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
    }).outputText, context);
    return context.exports;
  }
  modules.store = load('src/utils/uiPreferences.ts');
  modules.hook = load('src/hooks/usePersistentState.ts');
  modules.navigation = load('src/utils/navigation.ts');
  return {
    ...modules, values, events, localStorage,
    get writes() { return writes; },
    blockStorage() { blocked = true; },
    storageEvent(key) { for (const callback of [...events]) callback({ key }); },
    mount(key, initial, validate, date = false) {
      const instance = { index: 0, slots: [], notifications: 0 };
      let stateKey = key;
      return {
        read() {
          current = instance;
          instance.index = 0;
          return date ? modules.hook.usePersistentDate(stateKey) : modules.hook.usePersistentState(stateKey, initial, validate);
        },
        changeKey(next) { stateKey = next; },
        get notifications() { return instance.notifications; },
        unmount() { for (const slot of instance.slots) slot?.cleanup?.(); },
      };
    },
  };
}

test('preferences restore without overwriting saved values during initialization', () => {
  const f = fixture();
  f.values.set(f.store.UI_STORAGE_PREFIX + 'ai.open', 'true');
  const state = f.mount('ai.open', false);
  assert.equal(state.read()[0], true);
  assert.equal(f.writes, 0);
  state.unmount();
  assert.equal(f.events.size, 0);
});

test('functional updates use the latest value and synchronize mounted consumers', () => {
  const f = fixture();
  const first = f.mount('ai.open', false);
  const second = f.mount('ai.open', false);
  const toggle = first.read()[1];
  second.read();
  toggle(value => !value);
  assert.equal(first.read()[0], true);
  assert.equal(second.read()[0], true);
  second.read()[1](value => !value);
  assert.equal(first.read()[0], false);
  assert.equal(first.notifications, 2);
  assert.equal(second.notifications, 2);
  const restored = f.mount('ai.open', true);
  assert.equal(restored.read()[0], false);
  first.unmount(); second.unmount(); restored.unmount();
  assert.equal(f.events.size, 0);
});

test('invalid JSON, types, object shapes, and enum values fall back safely', () => {
  const f = fixture();
  for (const raw of ['{invalid', 'null', '123', '"sepia"', '{}']) {
    f.values.set(f.store.UI_STORAGE_PREFIX + 'appearance.theme', raw);
    assert.equal(f.store.readUiPreference('appearance.theme', 'dark', f.store.oneOf(['dark', 'light'])), 'dark');
  }
  assert.equal(f.store.decodePreference('{"enabled":"yes"}', { enabled: false }).enabled, false);
  assert.equal(f.store.decodePreference('{"enabled":true}', { enabled: false }).enabled, true);
});

test('blocked browser storage retains working in-memory UI state', () => {
  const f = fixture();
  f.blockStorage();
  const state = f.mount('appearance.theme', 'dark');
  assert.equal(state.read()[0], 'dark');
  state.read()[1]('light');
  assert.equal(state.read()[0], 'light');
  assert.equal(f.mount('appearance.theme', 'dark').read()[0], 'light');
});

test('storage events update other tabs and clearing storage resets preferences', () => {
  const f = fixture();
  const state = f.mount('appearance.theme', 'dark');
  state.read();
  f.values.set(f.store.UI_STORAGE_PREFIX + 'appearance.theme', '"light"');
  f.storageEvent(f.store.UI_STORAGE_PREFIX + 'appearance.theme');
  assert.equal(state.read()[0], 'light');
  assert.equal(state.notifications, 1);
  f.values.clear();
  f.storageEvent(null);
  assert.equal(state.read()[0], 'dark');
  assert.equal(state.notifications, 2);
  state.unmount();
  assert.equal(f.events.size, 0);
});

test('changing a preference key restores that key without copying the previous value', () => {
  const f = fixture();
  const state = f.mount('projects.1.tab', 'overview');
  state.read()[1]('team');
  state.changeKey('projects.2.tab');
  assert.equal(state.read()[0], 'overview');
  state.read()[1]('tasks');
  state.changeKey('projects.1.tab');
  assert.equal(state.read()[0], 'team');
  state.unmount();
});

test('calendar dates persist as ISO strings and preserve Date behavior and identity', () => {
  const f = fixture();
  const state = f.mount('calendar.currentDate', undefined, undefined, true);
  const initial = state.read()[0];
  assert.ok(initial instanceof Date);
  assert.equal(state.read()[0], initial);
  state.read()[1](new Date('2026-12-18T09:00:00Z'));
  assert.equal(state.read()[0].toISOString(), '2026-12-18T09:00:00.000Z');
  state.read()[1](previous => new Date(previous.getTime() + 86400000));
  assert.equal(state.read()[0].toISOString(), '2026-12-19T09:00:00.000Z');
  state.read()[1](new Date('invalid'));
  assert.equal(state.read()[0].toISOString(), '2026-12-19T09:00:00.000Z');
  f.values.set(f.store.UI_STORAGE_PREFIX + 'calendar.currentDate', '"invalid"');
  assert.ok(Number.isFinite(state.read()[0].getTime()));
  state.unmount();
});

test('legacy saved Settings restore raw strings and JSON without auto-saving drafts', () => {
  const f = fixture();
  f.values.set('language', 'de');
  f.values.set('sound', '{"enabled":false,"volume":35}');
  assert.equal(f.store.readSavedSetting('language', 'en'), 'de');
  assert.equal(f.store.readSavedSetting('sound', { enabled: true, volume: 70 }).volume, 35);
  assert.equal(f.store.readSavedSetting('missing', 'fallback'), 'fallback');
  assert.equal(f.writes, 0);
});

test('saved navigation preserves queries and hashes while excluding authentication and external URLs', () => {
  const f = fixture();
  const { isAppPage, getReturnPage } = f.navigation;
  const saved = '/calendar?eventId=51#details';
  f.store.writeUiPreference('navigation.lastPage', saved);
  assert.equal(getReturnPage(), saved);
  assert.equal(getReturnPage({ pathname: '/projects/7', search: '?tab=team', hash: '#members' }), '/projects/7?tab=team#members');
  for (const value of ['https://evil.example', '//evil.example', '/\\evil.example', '/login', '/oauth2/redirect?token=secret', '/not-a-page', '/tasks\n']) {
    assert.equal(isAppPage(value), false);
    f.store.writeUiPreference('navigation.lastPage', value);
    assert.equal(getReturnPage(), '/dashboard');
  }
});

test('UI storage remains separate from authentication and backend chat data', () => {
  const f = fixture();
  f.values.set('token', 'existing-token');
  f.store.writeUiPreference('ai.open', true);
  f.store.writeUiPreference('appearance.theme', 'light');
  assert.equal(f.values.get('token'), 'existing-token');
  assert.deepEqual([...f.values.keys()].sort(), ['projectflow.ui.v1:ai.open', 'projectflow.ui.v1:appearance.theme', 'token']);
});

test('the initial HTML applies the saved theme before React renders', () => {
  const script = fs.readFileSync(path.join(__dirname, '../index.html'), 'utf8').match(/<script>([\s\S]*?)<\/script>/)[1];
  for (const [raw, expected] of [['"light"', 'light'], ['"dark"', 'dark'], ['invalid JSON', 'dark']]) {
    const f = fixture();
    f.values.set(f.store.UI_STORAGE_PREFIX + 'appearance.theme', raw);
    const root = { style: {}, classList: { toggle(name, enabled) { assert.equal(name, 'dark'); root.dark = enabled; } } };
    vm.runInNewContext(script, { localStorage: f.localStorage, document: { documentElement: root } });
    assert.equal(root.dark, expected === 'dark');
    assert.equal(root.style.colorScheme, expected);
  }
});
