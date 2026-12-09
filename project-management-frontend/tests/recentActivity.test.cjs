const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const nodes = node => !node || typeof node !== 'object' ? [] : Array.isArray(node)
  ? node.flatMap(nodes) : [node, ...nodes(node.props?.children)];
const text = node => node == null || typeof node === 'boolean' ? '' : typeof node !== 'object'
  ? String(node) : Array.isArray(node) ? node.map(text).join('') : text(node.props?.children);

async function fixture(initial) {
  const slots = [], requests = [];
  let index, effects, tree, response = initial;
  const context = {
    exports: {}, console: { log() {}, error() {} },
    require(name) {
      if (name === 'react/jsx-runtime') return require(name);
      if (name === 'react') return {
        useState(initial) {
          const slot = index++;
          if (!(slot in slots)) slots[slot] = initial;
          return [slots[slot], value => { slots[slot] = typeof value === 'function' ? value(slots[slot]) : value; }];
        },
        useEffect(callback) { const slot = index++; if (!(slot in slots)) { slots[slot] = true; effects.push(callback); } },
      };
      if (name === '../../utils/profilePicture') return { getProfilePictureUrl: user => user?.profilePictureUrl || null };
      if (name === '../../api') return { __esModule: true, default: { async get(url) { requests.push(url); return { data: response }; } } };
      return new Proxy({ __esModule: true, default: name.split('/').pop() }, { get: (target, key) => target[key] ?? String(key) });
    },
  };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/components/dashboard/RecentActivity.tsx'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  const render = () => { index = 0; effects = []; tree = context.exports.default(); effects.forEach(effect => effect()); };
  render(); await new Promise(setImmediate); render();
  return {
    requests,
    get tree() { return tree; },
    async refresh(next) {
      response = next;
      const header = nodes(tree).find(n => n.type === 'CardHeader');
      await header.props.action.props.onClick(); render();
    },
  };
}

const activity = (type, id = 1) => ({
  id, type, action: 'performed action', content: `Title ${id}`, createdAt: '2026-11-19T10:00:00',
  user: { id: 1, firstName: 'Ada', lastName: 'Lovelace' }, entity: { id: 42, type: 'CALENDAR_EVENT' },
});

test('Meeting and Custom Event creation, updates and deletions use existing activity rows', async () => {
  for (const [type, label] of [['MEETING', 'meeting'], ['CUSTOM_EVENT', 'custom event']]) {
    for (const [operation, verb] of [['CREATED', 'created'], ['UPDATED', 'updated'], ['DELETED', 'deleted']]) {
      const f = await fixture([activity(`${type}_${operation}`)]);
      assert.deepEqual(f.requests, ['/activity/recent']);
      assert.ok(text(f.tree).includes(`Ada Lovelace ${verb} ${label} Title 1`));
      assert.ok(!text(f.tree).includes('performed action'));
      assert.equal(nodes(f.tree).filter(n => n.props?.className === 'flex items-start space-x-3').length, 1);
    }
  }
});

test('calendar activities preserve existing project/task history and server ordering after refresh', async () => {
  const history = [
    { ...activity('PROJECT_CREATED', 1), action: 'created project', content: 'Apollo' },
    { ...activity('TASK_UPDATED', 2), action: 'updated task', content: 'Launch' },
  ];
  const f = await fixture(history);
  const updated = [activity('CUSTOM_EVENT_DELETED', 3), ...history];
  await f.refresh(updated);
  const rows = nodes(f.tree).filter(n => n.props?.className === 'flex items-start space-x-3').map(text);
  assert.ok(rows[0].includes('deleted custom event Title 3'));
  assert.ok(rows[1].includes('created project Apollo'));
  assert.ok(rows[2].includes('updated task Launch'));
  const refreshed = await fixture(updated);
  assert.equal(text(refreshed.tree), text(f.tree));
});

test('legacy calendar types and unavailable actors render without hiding the history', async () => {
  const f = await fixture([
    { ...activity('CALENDAR_EVENT_UPDATED'), user: null },
    { ...activity('MEETING_CREATED', 2), user: { id: 2, name: 'Grace Hopper' } },
  ]);
  assert.ok(text(f.tree).includes('Unknown user updated calendar event Title 1'));
  assert.ok(text(f.tree).includes('Grace Hopper created meeting Title 2'));
});

test('the empty state includes Meetings and Custom Events without creating synthetic history', async () => {
  const f = await fixture([]);
  assert.ok(text(f.tree).includes('No recent activity'));
  assert.ok(text(f.tree).includes('meetings, and custom events'));
  assert.equal(nodes(f.tree).filter(n => n.props?.className === 'flex items-start space-x-3').length, 0);
});
