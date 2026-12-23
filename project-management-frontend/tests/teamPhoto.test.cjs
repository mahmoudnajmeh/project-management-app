const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const tick = () => new Promise(resolve => setImmediate(resolve));

function fixture() {
  const slots = [];
  const requests = [];
  const revoked = [];
  const created = [];
  let index = 0;
  let effects = [];
  let props = { teamId: 2, alt: 'Team two' };
  const react = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = initial;
      return [slots[slot], next => { slots[slot] = next; }];
    },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => value !== slots[slot].dependencies[i])) {
        slots[slot]?.cleanup?.();
        const effect = { dependencies };
        slots[slot] = effect;
        effects.push(() => { effect.cleanup = callback(); });
      }
    },
  };
  const context = {
    exports: {}, AbortController, console,
    localStorage: { getItem: () => 'test-token' },
    URL: {
      createObjectURL(blob) { created.push(blob); return `blob:photo-${created.length}`; },
      revokeObjectURL(url) { revoked.push(url); },
    },
    fetch(url, options) {
      return new Promise(resolve => requests.push({ url, options, resolve }));
    },
    require(name) {
      if (name === 'react') return react;
      if (name === 'react/jsx-runtime') return require(name);
      throw Error(`Unexpected import: ${name}`);
    },
  };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/components/team/TeamPhoto.tsx'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
  }).outputText, context);
  return {
    requests, created, revoked,
    render(next) {
      if (next) props = { ...props, ...next };
      index = 0;
      effects = [];
      const tree = context.exports.default(props);
      effects.forEach(effect => effect());
      return tree;
    },
    unmount() { slots.forEach(slot => slot?.cleanup?.()); },
  };
}

test('teams with no saved photo render the default avatar without a request', () => {
  const f = fixture();
  for (const photoReference of [undefined, null, '']) {
    assert.equal(f.render({ photoReference }).type, 'div');
    assert.equal(f.render().props.children.props.children, 'Team');
  }
  assert.equal(f.requests.length, 0);
});

test('saved photos load with authentication and release their blob on replacement or removal', async () => {
  const f = fixture();
  f.render({ photoReference: 'saved.png' });
  assert.equal(f.requests[0].url, '/api/teams/2/photo');
  assert.equal(f.requests[0].options.headers.Authorization, 'Bearer test-token');
  f.requests[0].resolve({ ok: true, blob: async () => 'saved-image' });
  await tick();
  assert.equal(f.render().type, 'img');
  assert.equal(f.render().props.src, 'blob:photo-1');
  f.render();
  assert.equal(f.requests.length, 1);
  assert.equal(f.render({ photoReference: 'replacement.png' }).type, 'div');
  assert.deepEqual(f.revoked, ['blob:photo-1']);
  f.requests[1].resolve({ ok: true, blob: async () => 'replacement-image' });
  await tick();
  assert.equal(f.render().props.src, 'blob:photo-2');
  assert.equal(f.render({ photoReference: null }).type, 'div');
  assert.deepEqual(f.revoked, ['blob:photo-1', 'blob:photo-2']);
  assert.equal(f.requests.length, 2);
});

test('late photo responses after removal or unmount cannot create stale object URLs', async () => {
  const f = fixture();
  f.render({ photoReference: 'saved.png' });
  f.render({ photoReference: null });
  assert.equal(f.requests[0].options.signal.aborted, true);
  f.requests[0].resolve({ ok: true, blob: async () => 'late-image' });
  await tick();
  assert.equal(f.created.length, 0);
  f.render({ photoReference: 'saved-again.png' });
  f.unmount();
  f.requests[1].resolve({ ok: true, blob: async () => 'late-image' });
  await tick();
  assert.equal(f.created.length, 0);
});

test('a saved photo returning 404 or failing to decode falls back without retry loops', async () => {
  const f = fixture();
  f.render({ photoReference: 'missing.png' });
  f.requests[0].resolve({ ok: false, status: 404 });
  await tick();
  assert.equal(f.render().type, 'div');
  assert.equal(f.requests.length, 1);
  f.render({ photoReference: 'invalid.png' });
  f.requests[1].resolve({ ok: true, blob: async () => 'invalid-image' });
  await tick();
  f.render().props.onError();
  assert.equal(f.render().type, 'div');
  assert.equal(f.requests.length, 2);
  f.unmount();
  assert.deepEqual(f.revoked, ['blob:photo-1']);
});
