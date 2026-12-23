const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function load(file, imports) {
  const context = { exports: {}, require: name => imports[name] };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText, context);
  return context.exports;
}

const membership = load('utils/teamMembers.ts', {});

function fixture() {
  const slots = [];
  let index = 0;
  let pending = [];
  let dirty = true;
  let tree;
  const owner = { id: 1, username: 'owner' };
  const data = { loading: true, user: owner, teams: [], accounts: Array.from({ length: 45 }, (_, id) => ({ id: id + 1 })) };
  const requests = [];
  let queryOptions;
  let queryData;
  let fetching;
  const refresh = async () => { queryData = await queryOptions.queryFn(); };
  const { useTeamMembership } = load('hooks/useTeamMembership.ts', {
    '@tanstack/react-query': { useQuery: options => {
      queryOptions = options;
      if (!fetching && options.enabled) fetching = refresh();
      return { data: queryData, isLoading: !queryData && !!options.enabled };
    } },
    '../api/teams': { teamsApi: { getMyTeams: async () => {
      requests.push('/teams/my-teams');
      return { data: data.teams };
    } } },
    '../utils/teamMembers': membership,
  });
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
      if (name === '../../hooks/useAuth') return { useAuth: () => ({ user: data.user }) };
      if (name === '../../hooks/useTeamMembership') return { useTeamMembership };
      if (name === '../../hooks/usePersistentState') return { usePersistentState: (key, initial) => hooks.useState(initial) };
      if (name === '../../utils/uiPreferences') return { oneOf: values => value => values.includes(value) };
      if (name === 'react/jsx-runtime') return require(name);
      if (name === '../../hooks/useProjects') return { useProjects: () => ({ myProjects: data.projects || [], isLoading: data.loading }) };
      if (name === '../../hooks/useTasks') return { useTasks: () => ({ myTasks: data.tasks || [], isLoading: data.loading }) };
      if (name === 'react-router-dom') return { useNavigate: () => () => {} };
      if (name === '../../api') throw Error('Dashboard must not request application accounts');
      return new Proxy({ __esModule: true, default: 'component' }, { get: (target, key) => target[key] ?? String(key) });
    },
  };
  const source = fs.readFileSync(path.join(__dirname, '../src/components/dashboard/Dashboard.tsx'), 'utf8');
  vm.runInNewContext(ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return {
    data,
    requests,
    refreshMembership: refresh,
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

test('dashboard counts the same two unique members across teams instead of 45 accounts', async () => {
  const f = fixture();
  const peer = { id: 2, username: 'peer' };
  f.data.teams = [
    { id: 10, createdBy: f.data.user, members: [peer] },
    { id: 11, createdBy: peer, members: [f.data.user, peer] },
  ];
  f.data.loading = false;
  f.render();
  await new Promise(resolve => setImmediate(resolve));
  f.render();
  const card = () => nodes(f.tree).find(node => node.props?.title === 'Team Members');
  assert.equal(f.data.accounts.length, 45);
  assert.equal(card().props.value, '2');
  assert.equal(card().props.change, undefined);
  assert.equal(membership.getTeamMembers(f.data.teams, f.data.user).length, 2);
  f.data.accounts.push({ id: 46, username: 'unrelated' });
  await f.refreshMembership();
  f.render();
  assert.equal(card().props.value, '2');
  assert.ok(f.requests.every(url => url === '/teams/my-teams'));
  f.data.teams = [{ id: 10, createdBy: f.data.user, members: [] }];
  await f.refreshMembership();
  f.render();
  assert.equal(card().props.value, '1');
  f.data.teams = [];
  await f.refreshMembership();
  f.render();
  assert.equal(card().props.value, '1');
});

test('membership query refreshes on invalidation and isolates signed-in users', async () => {
  const { QueryClient, QueryObserver } = require('@tanstack/react-query');
  let options;
  let teams = [];
  const { useTeamMembership } = load('hooks/useTeamMembership.ts', {
    '@tanstack/react-query': { useQuery: value => { options = value; return { data: teams }; } },
    '../api/teams': { teamsApi: { getMyTeams: async () => ({ data: teams }) } },
    '../utils/teamMembers': membership,
  });
  const user = { id: 1 };
  useTeamMembership(user);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const observer = new QueryObserver(client, options);
  const unsubscribe = observer.subscribe(() => {});
  try {
    await observer.refetch();
    teams = [{ createdBy: user, members: [{ id: 2 }] }];
    await client.invalidateQueries({ queryKey: ['my-teams'] });
    assert.equal(membership.getTeamMembers(observer.getCurrentResult().data, user).length, 2);
    teams = [];
    await client.invalidateQueries({ queryKey: ['my-teams'] });
    assert.equal(membership.getTeamMembers(observer.getCurrentResult().data, user).length, 1);
    useTeamMembership({ id: 3 });
    assert.equal(options.queryKey[1], 3);
    useTeamMembership(null);
    assert.equal(options.enabled, false);
  } finally {
    unsubscribe();
    client.clear();
  }
});
