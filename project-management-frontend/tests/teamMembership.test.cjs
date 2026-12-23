const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function load(file, imports = {}) {
  const context = {
    exports: {}, console, window: { scrollTo() {} },
    require(name) {
      if (name in imports) return imports[name];
      if (['react/jsx-runtime', 'zod'].includes(name)) return require(name);
      if (name.includes('/common/') || name.includes('/team/') || name.includes('/tasks/')) {
        return { __esModule: true, default: name.split('/').pop() };
      }
      if (name === 'lucide-react') return new Proxy({}, { get: (_, key) => key });
      throw Error(`Missing import: ${name}`);
    },
  };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return context.exports;
}

const { getApiError } = load('utils/apiError.ts');
const plain = value => JSON.parse(JSON.stringify(value));
const tick = () => new Promise(resolve => setImmediate(resolve));
function nodes(tree) {
  if (!tree || typeof tree !== 'object') return [];
  return [tree, ...[tree.props?.children].flat(Infinity).flatMap(nodes)];
}
const textOf = node => typeof node === 'string' || typeof node === 'number' ? String(node) : !node || typeof node !== 'object' ? '' : [node.props?.children].flat(Infinity).map(textOf).join('');
const find = (tree, predicate) => nodes(tree).find(predicate);

function renderer(file, imports) {
  const slots = [];
  let index = 0;
  let effects = [];
  let dirty = false;
  const react = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = typeof initial === 'function' ? initial() : initial;
      return [slots[slot], next => { slots[slot] = typeof next === 'function' ? next(slots[slot]) : next; dirty = true; }];
    },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => value !== slots[slot][i])) {
        slots[slot] = dependencies;
        effects.push(callback);
      }
    },
    useId: () => 'field-' + index++,
  };
  const { getTeamMembers } = load('utils/teamMembers.ts');
  const { useTeamMembership } = load('hooks/useTeamMembership.ts', {
    '@tanstack/react-query': { useQuery: options => {
      const [data, setData] = react.useState(undefined);
      react.useEffect(() => { if (options.enabled) options.queryFn().then(setData); }, options.queryKey);
      return { data, isLoading: !data, refetch: async () => { setData(await options.queryFn()); } };
    } },
    '../api/teams': imports['../../api/teams'],
    '../utils/teamMembers': { getTeamMembers },
  });
  const Component = load(file, { react, '../../hooks/useTeamMembership': { useTeamMembership }, ...imports }).default;
  return props => {
    let tree;
    let count = 0;
    do {
      assert.ok(count++ < 10);
      index = 0; effects = []; dirty = false;
      tree = Component(props || {});
      effects.forEach(effect => effect());
    } while (dirty);
    return tree;
  };
}

test('team invitations and project membership use the backend endpoint contracts', async () => {
  const calls = [];
  const api = Object.fromEntries(['get', 'post', 'put', 'delete'].map(method => [method, async (...args) => { calls.push([method, ...args]); return { data: [] }; }]));
  const { teamsApi } = load('api/teams.ts', { './api': { __esModule: true, default: api } });
  const { projectsApi } = load('api/projects.ts', { '.': { __esModule: true, default: api } });
  await teamsApi.inviteMember(3, 'member@example.com');
  await teamsApi.getInvitations();
  await teamsApi.acceptInvitation(3, 'email-token');
  await projectsApi.associateTeam(7, 3);
  await projectsApi.detachTeam(7);
  await projectsApi.getMembers(7);
  assert.deepEqual(plain(calls), [
    ['post', '/teams/3/invitations', { email: 'member@example.com' }],
    ['get', '/teams/invitations'],
    ['post', '/teams/3/invitations/accept', { token: 'email-token' }],
    ['put', '/projects/7/team/3'], ['delete', '/projects/7/team'], ['get', '/projects/7/members'],
  ]);
});

test('backend invitation validation preserves conflicts, missing users, and field errors', () => {
  for (const message of ['Only registered users can be invited', 'An invitation is already pending', 'Invitation has expired']) {
    assert.equal(getApiError({ response: { data: { error: message } } }, 'Fallback'), message);
  }
  assert.equal(getApiError({ response: { data: { errors: { email: 'Invalid email' } } } }, 'Fallback'), 'Invalid email');
  assert.equal(getApiError({ response: { data: { message: 'Access denied' } } }, 'Fallback'), 'Access denied');
  assert.equal(getApiError({ response: { data: 'Plain backend error' } }, 'Fallback'), 'Plain backend error');
});

function projectFixture(project, owner = 1) {
  const values = {};
  const saves = [];
  const errors = {};
  let initialized = false;
  let successes = 0;
  let resolveSave, rejectSave;
  const pending = new Promise((resolve, reject) => { resolveSave = resolve; rejectSave = reject; });
  const save = async payload => { saves.push(payload); await pending; };
  const render = renderer('components/projects/ProjectForm.tsx', {
    '@tanstack/react-query': { useQuery: () => ({ data: [{ id: 3, name: 'Team' }], isLoading: false, isError: false }) },
    '../../api/teams': { teamsApi: {} },
    '../../hooks/useAuth': { useAuth: () => ({ user: { id: owner } }) },
    '../../utils/apiError': { getApiError },
    '../../hooks/useProjects': { useProjects: () => ({ createProjectAsync: save, updateProjectAsync: save }) },
    '@hookform/resolvers/zod': { zodResolver() {} },
    'react-hook-form': { useForm(options) {
      if (!initialized) { Object.assign(values, options.defaultValues); initialized = true; }
      return { register: name => ({ name }), handleSubmit: callback => () => callback(values), setError: (key, error) => errors[key] = error, formState: { errors } };
    } },
  });
  return { values, saves, errors, resolveSave, rejectSave, render: () => render({ project, onSuccess: () => successes++ }), get successes() { return successes; } };
}

test('project creation submits an optional numeric team and waits for success', async () => {
  const f = projectFixture();
  const tree = f.render();
  assert.ok(find(tree, node => node.type === 'select' && node.props.name === 'teamId'));
  Object.assign(f.values, { name: 'New project', description: 'Details', teamId: '3' });
  const pending = tree.props.onSubmit();
  assert.equal(f.saves[0].teamId, 3);
  assert.equal(f.successes, 0);
  f.resolveSave(); await pending;
  assert.equal(f.successes, 1);
});

test('project editing initializes the team and distinguishes unchanged, changed, and detached teams', async () => {
  for (const [selection, expected] of [['3', undefined], ['4', 4], ['', null]]) {
    const f = projectFixture({ id: 7, name: 'Existing', description: 'Details', createdBy: { id: 1 }, team: { id: 3, name: 'Team' } });
    const tree = f.render();
    assert.equal(f.values.teamId, '3');
    f.values.teamId = selection;
    const pending = tree.props.onSubmit();
    assert.equal(f.saves[0].data.teamId, expected);
    f.resolveSave(); await pending;
  }
});

test('failed project saves retain the form and backend error; members cannot edit', async () => {
  const f = projectFixture();
  const tree = f.render();
  const pending = tree.props.onSubmit();
  f.rejectSave({ response: { data: 'Team association denied' } });
  await pending;
  assert.equal(f.successes, 0);
  assert.equal(f.errors.root.message, 'Team association denied');
  const member = projectFixture({ id: 7, createdBy: { id: 2 } });
  await member.render().props.onSubmit();
  assert.equal(member.saves.length, 0);
});

test('project mutations associate and detach teams and invalidate membership even after partial failure', async () => {
  const mutations = [], calls = [], invalidations = [];
  let fail = false;
  const projectsApi = {
    update: async (id, data) => { calls.push(['update', id, data]); return { data: { id } }; },
    associateTeam: async (id, teamId) => { calls.push(['associate', id, teamId]); if (fail) throw Error('Denied'); return { data: { id, team: { id: teamId } } }; },
    detachTeam: async id => { calls.push(['detach', id]); return { data: { id, team: null } }; },
  };
  const { useProjects } = load('hooks/useProjects.ts', {
    '@tanstack/react-query': {
      useQuery: () => ({ data: [] }), useMutation: options => { mutations.push(options); return {}; },
      useQueryClient: () => ({ invalidateQueries: key => invalidations.push(key), setQueryData() {} }),
    },
    '../api/projects': { projectsApi }, './useToast': { useToast: () => ({}) }, '../utils/apiError': { getApiError },
  });
  useProjects();
  const update = mutations[1];
  await update.mutationFn({ id: 7, data: { name: 'Project', teamId: 3 } });
  await update.mutationFn({ id: 7, data: { teamId: null } });
  await update.mutationFn({ id: 7, data: { name: 'Unchanged team' } });
  assert.deepEqual(plain(calls), [['update', 7, { name: 'Project' }], ['associate', 7, 3], ['update', 7, {}], ['detach', 7], ['update', 7, { name: 'Unchanged team' }]]);
  fail = true;
  await assert.rejects(update.mutationFn({ id: 7, data: { teamId: 4 } }));
  update.onSettled();
  assert.ok(invalidations.some(item => item.queryKey[0] === 'project-members'));
  assert.ok(invalidations.some(item => item.queryKey[0] === 'project-assignees'));
});

test('team Add Member invites by email and displays backend errors', async () => {
  const owner = { id: 1, username: 'owner', firstName: 'Owner', lastName: 'User', email: 'owner@example.com', role: 'ROLE_USER' };
  const peer = { ...owner, id: 2, username: 'peer' };
  const team = { id: 3, name: 'Team', createdBy: owner, members: [owner, peer] };
  let membershipTeams = [team, { ...team, id: 4, createdBy: peer }];
  const calls = [], invalidations = [];
  let failInvite = true;
  let invitations = [{ id: 8, teamId: 4, email: owner.email, expiresAt: '2027-01-01', accepted: false }];
  const render = renderer('components/team/Team.tsx', {
    'react-router-dom': { useSearchParams: () => [new URLSearchParams('invitation=email-token'), () => {}] },
    '../../hooks/usePersistentState': { usePersistentState: (key, initial) => [key === 'team.tab' ? 'teams' : initial, () => {}] },
    '../../utils/uiPreferences': { oneOf() {} }, '../../utils/profilePicture': { getProfilePictureUrl: () => null },
    '@tanstack/react-query': { useQueryClient: () => ({ invalidateQueries: key => invalidations.push(key) }) },
    '../../utils/apiError': { getApiError },
    '../../api/teams': { teamsApi: {
      getMyTeams: async () => ({ data: membershipTeams }), getInvitations: async () => ({ data: invitations }),
      inviteMember: async (...args) => { calls.push(['invite', ...args]); if (failInvite) throw { response: { data: { error: 'Only registered users can be invited' } } }; },
      acceptInvitation: async (...args) => { calls.push(['accept', ...args]); invitations = []; },
    } },
    '../../hooks/useToast': { useToast: () => ({ error() {}, success() {} }) },
    '../../hooks/useAuth': { useAuth: () => ({ user: owner }) },
    './ChatModal': { __esModule: true, default: 'ChatModal' }, './TeamPhoto': { __esModule: true, default: 'TeamPhoto' },
    './TeamInvitations': { __esModule: true, default: 'TeamInvitations' },
  });
  render(); await tick();
  let tree = render();
  assert.ok(textOf(tree).includes('All Members (2)'));
  const photo = find(tree, node => node.type === 'TeamPhoto');
  assert.ok(photo);
  const photoParent = find(tree, node => [node.props?.children].flat().includes(photo));
  assert.equal(nodes(photoParent).filter(node => node.type === 'Users').length, 0);
  find(tree, node => node.type === 'Button' && textOf(node).includes('Add Member')).props.onClick();
  tree = render();
  const modal = find(tree, node => node.type === 'Modal' && node.props.title === 'Invite Team Member');
  assert.equal(modal.props.isOpen, true);
  find(modal, node => node.type === 'Input').props.onChange({ target: { value: ' member@example.com ' } });
  tree = render();
  await find(tree, node => node.type === 'form' && textOf(node).includes('Send Invitation')).props.onSubmit({ preventDefault() {} });
  tree = render();
  assert.ok(find(tree, node => node.props?.role === 'alert' && textOf(node).includes('Only registered users')));
  assert.equal(find(tree, node => node.type === 'Modal' && node.props.title === 'Invite Team Member').props.isOpen, true);
  failInvite = false;
  await find(tree, node => node.type === 'form' && textOf(node).includes('Send Invitation')).props.onSubmit({ preventDefault() {} });
  tree = render();
  assert.deepEqual(calls[0], ['invite', 3, 'member@example.com']);
  assert.equal(find(tree, node => node.type === 'Modal' && node.props.title === 'Invite Team Member').props.isOpen, false);
  membershipTeams = [{ ...team, members: [owner] }];
  await find(tree, node => node.type === 'TeamInvitations').props.onAccepted();
  assert.ok(textOf(render()).includes('All Members (1)'));

});

test('project details show accepted members without tasks and reserve management controls for the owner', async () => {
  for (const userId of [1, 2]) {
    const project = { id: 7, name: 'Team project', createdBy: { id: 1 }, tasks: [] };
    const membership = [{ id: 1, username: 'owner' }, { id: 2, username: 'accepted-member', firstName: 'Accepted', lastName: 'Member' }];
    const calls = [];
    let projectId = '7';
    const profiles = [{ id: 1, profilePictureUrl: 'https://lh3.googleusercontent.com/owner?sz=128' }, { id: 2, profilePictureFileName: 'uploaded.png' }];
    const render = renderer('components/projects/ProjectDetails.tsx', {
      '../../utils/profilePicture': { getProfilePictureUrl: profile => profile.profilePictureUrl || (profile.profilePictureFileName ? `/api/users/profile-picture/${profile.profilePictureFileName}` : null) },
      '../../hooks/useTeamMembership': { useTeamMembership: () => ({ members: profiles }) },
      'react-router-dom': { useParams: () => ({ id: projectId }), useLocation: () => ({ key: projectId }), useNavigate: () => () => {} },
      '../../hooks/useAuth': { useAuth: () => ({ user: { id: userId } }) },
      '@tanstack/react-query': { useQuery: options => {
        options.queryFn();
        return { data: membership };
      } },
      '../../api/projects': { projectsApi: {
        getById: async id => ({ data: { ...project, id } }),
        getMembers: async id => { calls.push(id); return { data: membership }; },
      } },
      '../../api/tasks': { tasksApi: { getByProject: async () => ({ data: [] }) } },
      '../../hooks/useToast': { useToast: () => ({ success() {}, error() {} }) },
    });
    render(); await tick();
    let tree = render();
    assert.ok(textOf(tree).includes('Timeline'));
    find(tree, node => node.type === 'button' && textOf(node).startsWith('Team (')).props.onClick();
    tree = render();
    assert.ok(calls.includes(7));
    assert.ok(textOf(tree).includes('Accepted Member'));
    assert.ok(textOf(tree).includes('0 tasks'));
    assert.deepEqual(nodes(tree).filter(node => node.type === 'img').map(node => node.props.src), profiles.map(profile => profile.profilePictureUrl || `/api/users/profile-picture/${profile.profilePictureFileName}`));
    assert.equal(!!find(tree, node => node.type === 'Button' && textOf(node).includes('Edit Project')), userId === 1);
    assert.equal(!!find(tree, node => node.type === 'Button' && textOf(node) === 'Delete'), userId === 1);
    projectId = '8';
    render(); await tick();
    tree = render();
    assert.ok(textOf(tree).includes('Timeline'));
    assert.equal(textOf(tree).includes('2 people working on this project'), false);
  }
});
