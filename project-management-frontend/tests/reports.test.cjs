const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function load(file, imports) {
  const context = { exports: {}, require: imports, Date, Map, Set, AbortSignal };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return context.exports;
}

const utils = load('utils/reports.ts', () => ({}));
const project = { id: 1, name: 'KindMate', status: 'IN_PROGRESS' };
const task = (id, status, extra = {}) => ({ id, title: `Task ${id}`, status, priority: 'MEDIUM', project, ...extra });
const tasks = [task(1, 'DONE'), task(2, 'DONE'), task(3, 'IN_PROGRESS')];
const now = new Date('2026-12-24T12:00:00');

test('one project with two done tasks and one started task reports 67 percent', () => {
  const result = utils.summarizeReport([project], [...tasks, task(4, 'TODO', { project: { id: 2 } })], now);
  assert.equal(result.totalProjects, 1);
  assert.equal(result.totalTasks, 3);
  assert.equal(result.taskCompletionRate, 67);
  assert.equal(result.progress[0].percent, 67);
  assert.equal(result.projectCompletionRate, 0);
  assert.equal(result.taskStatuses.DONE, 2);
  assert.equal(result.taskStatuses.IN_PROGRESS, 1);
  assert.equal(result.taskStatuses.TODO, 0);
});

test('review tasks are represented and overdue is a separate overlapping count', () => {
  const result = utils.summarizeReport([project], [
    task(1, 'TODO', { dueDate: '2026-12-23T12:00:00' }),
    task(2, 'IN_PROGRESS', { dueDate: null }),
    task(3, 'REVIEW', { dueDate: '2026-12-23T12:00:00' }),
    task(4, 'DONE', { dueDate: '2026-12-23T12:00:00' }),
    task(5, 'TODO', { dueDate: '2026-12-25T12:00:00' }),
  ], now);
  assert.equal(result.overdueTasks, 2);
  assert.equal(result.taskStatuses.REVIEW, 1);
  assert.equal(Object.values(result.taskStatuses).reduce((a, b) => a + b), result.totalTasks);
  assert.equal(Object.values(result.priorities).reduce((a, b) => a + b), result.totalTasks);
});

test('project selection, duplicate tasks, empty projects and cancelled projects retain real totals', () => {
  const other = { id: 2, name: 'Other', status: 'CANCELLED' };
  const result = utils.summarizeReport([other], [...tasks, task(4, 'REVIEW', { project: other }), task(4, 'REVIEW', { project: other })], now);
  assert.equal(result.totalTasks, 1);
  assert.equal(result.projectStatuses.CANCELLED, 1);
  assert.equal(result.taskStatuses.REVIEW, 1);
  assert.equal(utils.summarizeReport([], tasks).totalTasks, 0);
  assert.equal(utils.summarizeReport([], []).taskCompletionRate, 0);
  assert.equal(utils.summarizeReport([project], []).progress[0].percent, 0);
});

test('CSV uses the selected records and escapes commas, quotes and line breaks', () => {
  const special = { ...project, name: 'A, "quoted" project' };
  const report = utils.summarizeReport([special], [task(1, 'DONE', { title: 'Line one\nLine "two"', project: special, assignedUser: null })]);
  const csv = utils.reportToCSV(report, special.name, now);
  assert.ok(csv.includes('"Task completion","100%"'));
  assert.ok(csv.includes('"Project scope","A, ""quoted"" project"'));
  assert.ok(csv.includes('"Line one\nLine ""two"""'));
  assert.ok(csv.includes('"Unassigned"'));
  assert.ok(!csv.includes('Invalid Date'));
});

function apiFixture({ projects = [project], getTasks = async () => ({ data: tasks }) } = {}) {
  const calls = [];
  const { reportsApi } = load('api/reports.ts', name => {
    if (name === './projects') return { projectsApi: { getMyProjects: async () => {
      calls.push('/projects/my-projects');
      return { data: projects };
    } } };
    if (name === './tasks') return { tasksApi: { getByProject: async (id, config) => {
      calls.push(`/tasks/project/${id}`);
      return getTasks(id, config);
    } } };
    throw Error(`Unexpected import: ${name}`);
  });
  return { reportsApi, calls };
}

test('reports fetch only the same projects as the Projects page and their tasks', async () => {
  const fixture = apiFixture({ projects: [project, project] });
  const data = await fixture.reportsApi.getCurrent();
  assert.deepEqual(fixture.calls, ['/projects/my-projects', '/tasks/project/1']);
  assert.equal(data.projects.length, 1);
  assert.equal(data.tasks.length, 3);
});

test('failed or malformed report requests fail rather than displaying zero or partial totals', async () => {
  const failed = apiFixture({ getTasks: async () => { throw Error('Offline'); } });
  await assert.rejects(() => failed.reportsApi.getCurrent(), /Offline/);
  await assert.rejects(() => apiFixture({ projects: {} }).reportsApi.getCurrent(), /Invalid projects/);
  await assert.rejects(() => apiFixture({ getTasks: async () => ({ data: null }) }).reportsApi.getCurrent(), /Invalid tasks/);
  const empty = apiFixture({ projects: [] });
  assert.equal((await empty.reportsApi.getCurrent()).tasks.length, 0);
  assert.deepEqual(empty.calls, ['/projects/my-projects']);
});

test('cancelling a report query cancels its pending task request', async () => {
  const controller = new AbortController();
  let started;
  const ready = new Promise(resolve => { started = resolve; });
  const fixture = apiFixture({ getTasks: async (id, config) => {
    assert.equal(config.timeout, 15000);
    started();
    return new Promise((resolve, reject) => config.signal.addEventListener('abort', () => reject(Error('Cancelled')), { once: true }));
  } });
  const loading = fixture.reportsApi.getCurrent({ signal: controller.signal });
  await ready;
  controller.abort();
  await assert.rejects(loading, /Cancelled/);
});

const nodes = node => !node || typeof node !== 'object' ? [] : Array.isArray(node)
  ? node.flatMap(nodes) : [node, ...nodes(node.props?.children)];
const content = node => node == null ? '' : typeof node !== 'object' ? String(node)
  : Array.isArray(node) ? node.map(content).join('') : content(node.props?.children);

function renderReport(query, selected = 'all', auth = { user: { id: 42 }, isLoading: false, initialLoad: false }) {
  let options;
  const { default: Reports } = load('pages/Reports.tsx', name => {
    if (name === 'react') return { useState: () => [selected, () => {}] };
    if (name === 'react/jsx-runtime') return require(name);
    if (name === '@tanstack/react-query') return { useQuery: value => { options = value; return query; } };
    if (name === '../hooks/useAuth') return { useAuth: () => auth };
    if (name === '../utils/reports') return utils;
    if (name === '../api/reports') return { reportsApi: { getCurrent() {} } };
    if (name === '../hooks/useToast') return { useToast: () => ({ success() {}, error() {} }) };
    return new Proxy({ __esModule: true, default: 'component' }, { get: (target, key) => target[key] ?? String(key) });
  });
  const tree = Reports();
  return { tree, options };
}

test('report cards, per-project progress and all status sections display consistent real counts', () => {
  const { tree, options } = renderReport({ data: { projects: [project], tasks }, isFetching: false });
  const text = content(tree);
  assert.ok(text.includes('67%'));
  assert.ok(text.includes('2 of 3 tasks done'));
  assert.ok(text.includes('0 of 1 projects marked completed'));
  assert.ok(text.includes('0Review'));
  assert.ok(text.includes('1In progress'));
  assert.ok(!text.includes('Last 30 days'));
  assert.equal(options.queryKey[1], 42);
  assert.equal(options.staleTime, 0);
  assert.equal(options.refetchOnMount, 'always');
});

test('report errors replace metrics and export controls instead of showing invented zeros', () => {
  const { tree } = renderReport({ isError: true, data: { projects: [project], tasks } });
  assert.equal(tree.props.role, 'alert');
  assert.ok(content(tree).includes('Unable to load'));
  assert.ok(!content(tree).includes('Total Tasks'));
  assert.equal(nodes(tree).filter(node => node.props?.children === 'Try again').length, 1);
});

test('choosing a project filters both cards and exports to that project', () => {
  const other = { id: 2, name: 'Other', status: 'PLANNED' };
  const { tree } = renderReport({ data: { projects: [project, other], tasks: [...tasks, task(4, 'TODO', { project: other })] } }, '1');
  assert.ok(content(tree).includes('2 of 3 tasks done'));
  assert.ok(content(tree).includes('0 of 1 projects marked completed'));
});

test('a disabled pending report query does not trap a missing profile behind a loading spinner', () => {
  const { tree, options } = renderReport({ isPending: true, isLoading: false }, 'all', {
    user: null, isLoading: false, initialLoad: false,
  });
  assert.equal(options.enabled, false);
  assert.equal(tree.props.role, 'alert');
  assert.ok(content(tree).includes('Try again'));
});

test('authentication and active report requests display loading only while they are loading', () => {
  assert.ok(!content(renderReport({ isPending: true, isLoading: false }, 'all', {
    user: null, isLoading: false, initialLoad: true,
  }).tree).includes('Unable to load'));
  const { tree, options } = renderReport({ isPending: true, isLoading: true });
  assert.ok(!content(tree).includes('Unable to load'));
  assert.equal(options.enabled, true);
  assert.equal(options.retry, false);
});

test('Start appears only for to-do tasks and successful status updates await persistence', async () => {
  for (const status of ['TODO', 'IN_PROGRESS', 'REVIEW', 'DONE']) {
    const calls = [];
    let save;
    const pending = new Promise(resolve => { save = resolve; });
    const { default: TaskCard } = load('components/tasks/TaskCard.tsx', name => {
      if (name === 'react') return { useState: initial => [initial, () => {}], useRef: () => ({ current: null }), useEffect() {} };
      if (name === 'react/jsx-runtime') return require(name);
      if (name === '../../hooks/useAuth') return { useAuth: () => ({ user: { id: 1 } }) };
      if (name === '../../hooks/useTasks') return { useTasks: () => ({ updateTaskAsync: async update => { calls.push(update); await pending; } }) };
      if (name === '../../hooks/useToast') return { useToast: () => ({ success: () => calls.push('success'), error() {} }) };
      return new Proxy({ __esModule: true, default: 'component' }, { get: (target, key) => target[key] ?? String(key) });
    });
    const tree = TaskCard({ task: task(1, status, { assignedUser: { id: 1, firstName: 'Test', lastName: 'User' } }) });
    const start = nodes(tree).find(node => node.type === 'button' && content(node).trim() === 'Start');
    assert.equal(!!start, status === 'TODO');
    if (start) {
      const updating = start.props.onClick();
      assert.equal(calls.length, 1);
      assert.equal(calls[0].data.status, 'IN_PROGRESS');
      save();
      await updating;
      assert.equal(calls.at(-1), 'success');
    }
  }
});
