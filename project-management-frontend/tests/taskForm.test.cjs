const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const tick = () => new Promise(resolve => setImmediate(resolve));

function fixture(task) {
  const projects = [{ id: 42, name: 'Accessible project', createdBy: { id: 1 } }, { id: 43, name: 'Other project', createdBy: { id: 1 } }];
  const requests = [];
  const pending = new Map();
  const cache = new Map();
  const values = {};
  const slots = [];
  const saves = [];
  let initialized = false;
  let index = 0;
  let effects = [];
  let dirty = true;
  let tree;
  let successes = 0;
  let resolveSave;
  let rejectSave;
  const save = new Promise((resolve, reject) => { resolveSave = resolve; rejectSave = reject; });
  const getValues = name => values[name];
  const setValue = (name, value) => { if (values[name] !== value) { values[name] = value; dirty = true; } };
  const same = (a, b) => a && a.length === b.length && a.every((value, i) => Object.is(value, b[i]));
  const context = {
    exports: {},
    console: { error() {} },
    require(name) {
      if (name === 'react/jsx-runtime') return require(name);
      if (name === 'zod') return require(name);
      if (name === 'react') return {
        useId() { return 'task-field-' + index++; },
        useMemo(callback, dependencies) {
          const slot = index++;
          if (!same(slots[slot]?.dependencies, dependencies)) slots[slot] = { value: callback(), dependencies };
          return slots[slot].value;
        },
        useEffect(callback, dependencies) {
          const slot = index++;
          if (!same(slots[slot], dependencies)) { slots[slot] = dependencies; effects.push(callback); }
        },
      };
      if (name === 'react-hook-form') return {
        useForm(options) {
          if (!initialized) { Object.assign(values, options.defaultValues); initialized = true; }
          return { register: name => ({ name }), control: values, getValues, setValue, formState: { errors: {} }, handleSubmit: callback => () => callback({ ...values }) };
        },
        useWatch({ name }) { return values[name]; },
      };
      if (name === '@hookform/resolvers/zod') return { zodResolver: () => undefined };
      if (name === '../../hooks/useProjects') return { useProjects: () => ({ myProjects: projects, isLoading: false }) };
      if (name === '../../hooks/useAuth') return { useAuth: () => ({ user: { id: 1 } }) };
      if (name === '../../hooks/useTasks') return { useTasks: () => ({
        async createTaskAsync(payload) { saves.push(['create', payload]); await save; },
        async updateTaskAsync(payload) { saves.push(['update', payload]); await save; },
        isCreating: false, isUpdating: false,
      }) };
      if (name === '../../api') return { __esModule: true, default: {
        get(url, options) {
          assert.ok(options.signal);
          requests.push(url);
          return new Promise((resolve, reject) => pending.set(url, { resolve, reject }));
        },
      } };
      if (name === '@tanstack/react-query') return { useQuery(options) {
        const key = options.queryKey.join(':');
        if (options.enabled && !cache.has(key)) {
          const entry = { data: undefined, isFetching: true, isSuccess: false, isError: false };
          cache.set(key, entry);
          options.queryFn({ signal: new AbortController().signal }).then(data => {
            Object.assign(entry, { data, isFetching: false, isSuccess: true });
          }, () => Object.assign(entry, { isFetching: false, isError: true }));
        }
        return cache.get(key) ?? { data: undefined, isFetching: false, isSuccess: false, isError: false };
      } };
      if (name === '../common/Button') return { __esModule: true, default: 'Button' };
      if (name === '../common/Input') return { __esModule: true, default: 'Input' };
      return new Proxy({}, { get: (target, key) => String(key) });
    },
  };
  const source = fs.readFileSync(path.join(__dirname, '../src/components/tasks/TaskForm.tsx'), 'utf8');
  vm.runInNewContext(ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return {
    values, requests, saves,
    get tree() { return tree; },
    get successes() { return successes; },
    finishSave: resolveSave,
    failSave: rejectSave,
    setProjects(next) { projects.splice(0, projects.length, ...next); },
    render() {
      dirty = true;
      let renders = 0;
      while (dirty) {
        assert.ok(++renders < 10);
        dirty = false; index = 0; effects = [];
        tree = context.exports.default({ task, onSuccess: () => { successes += 1; } });
        for (const effect of effects) effect();
      }
    },
    async resolveUsers(id, users) { pending.get(`/users/project/${id}/assignees`).resolve({ data: users }); await tick(); },
    async rejectUsers(id) { pending.get(`/users/project/${id}/assignees`).reject(Error('Forbidden')); await tick(); },
  };
}

function nodes(node) {
  if (!node || typeof node !== 'object') return [];
  if (Array.isArray(node)) return node.flatMap(nodes);
  return [node, ...nodes(node.props?.children)];
}

const user = id => ({ id, username: 'user-' + id, firstName: 'User', lastName: String(id) });
const submit = f => nodes(f.tree).find(node => node.type === 'Button' && node.props.type === 'submit');

test('new tasks do not assume project 1 or request assignees before a real project is selected', () => {
  const f = fixture(); f.render();
  assert.equal(f.values.projectId, '');
  assert.deepEqual(f.requests, []);
  assert.equal(submit(f).props.disabled, true);
  f.values.projectId = '1'; f.render();
  assert.deepEqual(f.requests, []);
  assert.equal(submit(f).props.disabled, true);
});

test('project-specific assignees load with cancellation support and invalid selections are reset', async () => {
  const f = fixture(); f.render();
  f.values.projectId = '42'; f.render();
  assert.deepEqual(f.requests, ['/users/project/42/assignees']);
  assert.equal(submit(f).props.disabled, true);
  await f.resolveUsers(42, [user(1)]); f.render();
  assert.equal(f.values.assignedUserId, '1');
  assert.equal(submit(f).props.disabled, false);
  f.values.projectId = '43'; f.render();
  await f.resolveUsers(43, [user(7)]); f.render();
  assert.equal(f.values.assignedUserId, '');
  assert.equal(submit(f).props.disabled, true);
});

test('late assignee responses cannot replace the currently selected project users', async () => {
  const f = fixture(); f.render();
  f.values.projectId = '42'; f.render();
  f.values.projectId = '43'; f.render();
  await f.resolveUsers(43, [user(7)]); f.render();
  f.values.assignedUserId = '7';
  await f.resolveUsers(42, [user(1)]); f.render();
  const options = nodes(f.tree).filter(node => node.type === 'option').map(node => String(node.props.value));
  assert.ok(options.includes('7'));
  assert.ok(!options.includes('1'));
  assert.equal(f.values.assignedUserId, '7');
});

test('failed assignee loading blocks submission and displays a retryable error', async () => {
  const f = fixture(); f.render();
  f.values.projectId = '42'; f.render();
  await f.rejectUsers(42); f.render();
  assert.equal(submit(f).props.disabled, true);
  assert.ok(nodes(f.tree).some(node => node.props?.role === 'alert'));
});

test('task creation waits for the server and preserves the selected project, assignee, and date', async () => {
  const f = fixture(); f.render();
  f.values.projectId = '42'; f.render(); await f.resolveUsers(42, [user(1)]); f.render();
  Object.assign(f.values, { title: 'New task', description: 'Task details', dueDate: '2026-12-15' });
  const saving = f.tree.props.onSubmit();
  assert.equal(f.successes, 0);
  assert.equal(f.saves[0][1].projectId, 42);
  assert.equal(f.saves[0][1].assignedUserId, 1);
  assert.equal(f.saves[0][1].dueDate, '2026-12-15T23:59:59');
  f.finishSave(); await saving;
  assert.equal(f.successes, 1);
});

test('save failure retains the form and does not signal successful creation', async () => {
  const f = fixture(); f.render();
  f.values.projectId = '42'; f.render(); await f.resolveUsers(42, [user(1)]); f.render();
  f.values.title = 'Keep this draft';
  const saving = f.tree.props.onSubmit(); f.failSave(Error('Server rejected task')); await saving;
  assert.equal(f.successes, 0);
  assert.equal(f.values.title, 'Keep this draft');
});

test('editing keeps the existing task project and assignee', async () => {
  const task = { id: 77, title: 'Existing', description: 'Details', project: { id: 42, name: 'Project' }, assignedUser: user(7), priority: 'HIGH', dueDate: '2026-12-15T12:00:00Z' };
  const f = fixture(task); f.render();
  assert.equal(f.values.projectId, '42');
  await f.resolveUsers(42, [user(1), user(7)]); f.render();
  assert.equal(f.values.assignedUserId, '7');
  const saving = f.tree.props.onSubmit(); f.finishSave(); await saving;
  assert.equal(f.saves[0][0], 'update');
  assert.equal(f.saves[0][1].id, 77);
});


test('team members cannot create or reassign tasks in another owner project', async () => {
  const f = fixture();
  f.setProjects([{ id: 42, name: 'Team project', createdBy: { id: 2 } }]);
  f.render();
  f.values.projectId = '42'; f.render();
  assert.equal(f.requests.length, 0);
  assert.equal(submit(f).props.disabled, true);
  await f.tree.props.onSubmit();
  assert.equal(f.saves.length, 0);

  const existing = fixture({ id: 77, title: 'Existing', description: 'Details', project: { id: 42, name: 'Team project' }, assignedUser: user(1), priority: 'HIGH' });
  existing.setProjects([{ id: 42, name: 'Team project', createdBy: { id: 2 } }]);
  existing.render(); await existing.resolveUsers(42, [user(1), user(7)]); existing.render();
  const assignee = nodes(existing.tree).find(node => node.type === 'select' && node.props.name === 'assignedUserId');
  assert.equal(assignee.props.disabled, true);
  existing.values.assignedUserId = '7';
  await existing.tree.props.onSubmit();
  assert.equal(existing.saves.length, 0);
});
