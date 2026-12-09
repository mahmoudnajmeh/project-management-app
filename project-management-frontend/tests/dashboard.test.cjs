const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function fixture() {
  const slots = [];
  let index = 0;
  let pending = [];
  let dirty = true;
  let tree;
  const data = { loading: true };
  const same = (a, b) => a && a.length === b.length && a.every((value, i) => Object.is(value, b[i]));
  const hooks = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = initial;
      return [slots[slot], next => {
        const value = typeof next === 'function' ? next(slots[slot]) : next;
        if (!Object.is(value, slots[slot])) { slots[slot] = value; dirty = true; }
      }];
    },
    useMemo(callback, dependencies) {
      const slot = index++;
      if (!same(slots[slot]?.dependencies, dependencies)) slots[slot] = { value: callback(), dependencies };
      return slots[slot].value;
    },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!same(slots[slot], dependencies)) { slots[slot] = dependencies; pending.push(callback); }
    },
  };
  const context = {
    exports: {},
    require(name) {
      if (name === 'react') return hooks;
      if (name === '../../hooks/usePersistentState') return { usePersistentState: (key, initial) => hooks.useState(initial) };
      if (name === '../../utils/uiPreferences') return { oneOf: values => value => values.includes(value) };
      if (name === 'react/jsx-runtime') return require(name);
      if (name === '../../hooks/useProjects') return { useProjects: () => ({ myProjects: data.projects || [], isLoading: data.loading }) };
      if (name === '../../hooks/useTasks') return { useTasks: () => ({ myTasks: data.tasks || [], isLoading: data.loading }) };
      if (name === 'react-router-dom') return { useNavigate: () => () => {} };
      if (name === '../../api') return { __esModule: true, default: { get: async () => ({ data: [] }) } };
      return new Proxy({ __esModule: true, default: 'component' }, { get: (target, key) => target[key] ?? String(key) });
    },
  };
  const source = fs.readFileSync(path.join(__dirname, '../src/components/dashboard/Dashboard.tsx'), 'utf8');
  vm.runInNewContext(ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return {
    data,
    get tree() { return tree; },
    render() {
      dirty = true;
      let commits = 0;
      while (dirty) {
        assert.ok(++commits < 20, 'dashboard effects must settle rather than form a render loop');
        dirty = false;
        index = 0;
        pending = [];
        tree = context.exports.default();
        for (const effect of pending) effect();
      }
      return commits;
    },
  };
}

function nodes(node) {
  if (!node || typeof node !== 'object') return [];
  if (Array.isArray(node)) return node.flatMap(nodes);
  return [node, ...nodes(node.props?.children)];
}

test('pending query fallback arrays do not produce a dashboard state/effect cycle', async () => {
  const f = fixture();
  assert.equal(f.render(), 1);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(f.render(), 1);
  f.data.loading = false;
  assert.equal(f.render(), 1);
  const text = nodes(f.tree).map(node => node.props?.children);
  assert.ok(text.includes('No projects yet'));
  assert.ok(text.includes('No upcoming tasks'));
});

test('derived dashboard lists preserve sorting, filtering, limits, and source data', async () => {
  const f = fixture();
  f.render();
  await new Promise(resolve => setImmediate(resolve));
  f.data.loading = false;
  f.data.projects = Array.from({ length: 6 }, (_, i) => ({ id: i, name: `Project ${i}`, createdAt: `2026-11-${10 + i}T00:00:00Z` }));
  f.data.tasks = Array.from({ length: 8 }, (_, i) => ({ id: i, title: `Task ${i}`, dueDate: `2026-11-${18 - i}T00:00:00Z`, status: i === 7 ? 'DONE' : 'TODO' }));
  const original = JSON.stringify([f.data.projects, f.data.tasks]);
  assert.equal(f.render(), 1);
  const titles = nodes(f.tree).filter(node => node.type === 'h4').map(node => node.props.children);
  assert.deepEqual(titles, ['Project 5', 'Project 4', 'Project 3', 'Project 2', 'Task 6', 'Task 5', 'Task 4', 'Task 3', 'Task 2']);
  assert.equal(JSON.stringify([f.data.projects, f.data.tasks]), original);
  const select = nodes(f.tree).find(node => node.type === 'select');
  select.props.onChange({ target: { value: 'month' } });
  assert.equal(f.render(), 1);
  assert.equal(nodes(f.tree).find(node => node.type === 'select').props.value, 'month');
});
