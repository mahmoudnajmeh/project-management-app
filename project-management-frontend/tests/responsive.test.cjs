const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function load(file, requireModule, globals = {}) {
  const source = fs.readFileSync(path.join(__dirname, '..', file), 'utf8');
  const output = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX } }).outputText;
  const context = { exports: {}, require: requireModule, ...globals };
  vm.runInNewContext(output, context);
  return context.exports;
}

test('overlapping overlays retain the body scroll lock until the final owner closes', () => {
  const document = { body: { style: { overflow: 'auto' } } };
  let cleanup;
  const { useBodyScrollLock } = load('src/hooks/useBodyScrollLock.ts', () => ({ useEffect: effect => { cleanup = effect(); } }), { document });
  useBodyScrollLock(true);
  const first = cleanup;
  useBodyScrollLock(false);
  assert.equal(cleanup, undefined);
  assert.equal(document.body.style.overflow, 'hidden');
  useBodyScrollLock(true);
  const second = cleanup;
  first();
  assert.equal(document.body.style.overflow, 'hidden');
  second();
  assert.equal(document.body.style.overflow, 'auto');
  useBodyScrollLock(true);
  cleanup();
  useBodyScrollLock(true);
  assert.equal(document.body.style.overflow, 'hidden');
  cleanup();
  assert.equal(document.body.style.overflow, 'auto');
});

test('responsive media state is correct on the first render and follows breakpoint changes', () => {
  const listeners = new Set();
  const media = { matches: true, addEventListener: (event, listener) => listeners.add(listener), removeEventListener: (event, listener) => listeners.delete(listener) };
  let unsubscribe;
  let snapshot;
  let changed = 0;
  const { useMediaQuery } = load('src/hooks/useMediaQuery.ts', () => ({
    useMemo: callback => callback(), useCallback: callback => callback,
    useSyncExternalStore(subscribe, getSnapshot) {
      snapshot = getSnapshot;
      unsubscribe = subscribe(() => { changed += 1; });
      return getSnapshot();
    },
  }), { window: { matchMedia: query => { assert.equal(query, '(min-width: 1024px)'); return media; } } });
  assert.equal(useMediaQuery('(min-width: 1024px)'), true);
  media.matches = false;
  for (const listener of listeners) listener();
  assert.equal(snapshot(), false);
  assert.equal(changed, 1);
  unsubscribe();
  assert.equal(listeners.size, 0);
});

test('floating panels fit the usable viewport and reposition without redundant state updates', () => {
  const events = new Map();
  const effects = [];
  let state = { visibility: 'hidden' };
  let updates = 0;
  let closed = 0;
  let disconnected = false;
  const target = {
    addEventListener(event, listener) { events.set(event, listener); },
    removeEventListener(event, listener) { if (events.get(event) === listener) events.delete(event); },
  };
  const viewport = { width: 320, height: 568, offsetLeft: 0, offsetTop: 0, ...target };
  const document = { body: {}, documentElement: { clientWidth: 305 }, ...target };
  const window = { visualViewport: viewport, innerHeight: 568, ...target };
  const rect = { right: 280, bottom: 56, width: 32, height: 32 };
  const anchorRef = { current: { getBoundingClientRect: () => rect } };
  const { default: FloatingPanel } = load('src/components/common/FloatingPanel.tsx', name => {
    if (name === 'react/jsx-runtime') return require(name);
    if (name === 'react') return {
      useLayoutEffect: effect => effects.push(effect),
      useState: () => [state, callback => { const next = callback(state); if (next !== state) updates += 1; state = next; }],
    };
    if (name === 'react-dom') return { createPortal: (tree, container) => { assert.equal(container, document.body); return tree; } };
    if (name === '../../utils/helpers') return { cn: (...values) => values.filter(Boolean).join(' ') };
    throw new Error(name);
  }, { window, document, ResizeObserver: class { observe() {} disconnect() { disconnected = true; } } });
  FloatingPanel({ anchorRef, width: 384, onClose: () => { closed += 1; }, children: 'content' });
  const cleanups = effects.map(effect => effect());
  assert.equal(state.width, 281);
  assert.equal(state.left, 12);
  assert.equal(state.top, 64);
  assert.equal(state.maxHeight, 384);
  assert.equal(state.visibility, undefined);
  events.get('resize')();
  assert.equal(updates, 1);
  viewport.height = 160;
  events.get('resize')();
  assert.equal(state.maxHeight, 84);
  viewport.width = 844;
  document.documentElement.clientWidth = 829;
  viewport.height = 390;
  rect.right = 820;
  events.get('resize')();
  assert.equal(state.width, 384);
  assert.equal(state.left, 433);
  assert.equal(state.maxHeight, 314);
  events.get('keydown')({ key: 'Escape' });
  assert.equal(closed, 1);
  rect.width = 0;
  events.get('resize')();
  assert.equal(closed, 2);
  cleanups.forEach(cleanup => cleanup());
  assert.equal(disconnected, true);
  assert.equal(events.size, 0);
});
