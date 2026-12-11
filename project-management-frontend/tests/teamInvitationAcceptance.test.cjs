const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const tick = () => new Promise(resolve => setImmediate(resolve));
const tokenFor = (teamId = 4, email = 'member@example.com', exp = Date.now() / 1000 + 3600) =>
  `header.${Buffer.from(JSON.stringify({ teamId, sub: email, exp })).toString('base64url')}.signature`;

function load(file, imports = {}, globals = {}) {
  const context = {
    exports: {}, URL, URLSearchParams, TextDecoder, Uint8Array, atob, console,
    require(name) {
      if (name in imports) return imports[name];
      if (['react/jsx-runtime', 'zod'].includes(name)) return require(name);
      if (name.includes('/common/')) return { __esModule: true, default: name.split('/').pop() };
      if (name === 'lucide-react') return new Proxy({}, { get: (_, key) => key });
      throw Error(`Missing import: ${name}`);
    },
    ...globals,
  };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return context.exports;
}

function browser(link = '/team', storage = new Map()) {
  const window = {
    location: { href: `https://app.example${link}` },
    sessionStorage: {
      getItem: key => storage.get(key) ?? null,
      setItem: (key, value) => storage.set(key, value),
      removeItem: key => storage.delete(key),
    },
    history: { state: { existing: true }, replaceState(state, unused, url) {
      this.state = state;
      window.location.href = new URL(url, window.location.href).href;
    } },
  };
  return { window, storage, invitations: load('utils/teamInvitation.ts', {}, { window }) };
}

function nodes(tree) {
  if (!tree || typeof tree !== 'object') return [];
  return [tree, ...[tree.props?.children].flat(Infinity).flatMap(nodes)];
}
const textOf = node => typeof node === 'string' || typeof node === 'number' ? String(node)
  : !node || typeof node !== 'object' ? '' : [node.props?.children].flat(Infinity).map(textOf).join('');
const find = (tree, predicate) => nodes(tree).find(predicate);

function renderer(file, imports, globals) {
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
    useRef(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = { current: initial };
      return slots[slot];
    },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => value !== slots[slot][i])) {
        slots[slot] = dependencies;
        effects.push(callback);
      }
    },
  };
  const Component = load(file, { react, ...imports }, globals).default;
  return props => {
    let tree, count = 0;
    do {
      assert.ok(count++ < 10);
      index = 0; effects = []; dirty = false;
      tree = Component(props || {});
      effects.forEach(effect => effect());
    } while (dirty);
    return tree;
  };
}

test('capture strips only the invitation parameter and stores credentials outside URL and history state', () => {
  const token = tokenFor();
  const f = browser(`/team?view=teams&invitation=${token}#invitations`);
  f.invitations.captureTeamInvitation();
  assert.equal(f.window.location.href, 'https://app.example/team?view=teams#invitations');
  assert.equal(JSON.stringify(f.window.history.state), '{"existing":true}');
  assert.equal(f.invitations.getTeamInvitationToken(4, 'MEMBER@example.com'), token);
  assert.equal(f.invitations.getTeamInvitationToken(5, 'member@example.com'), undefined);
  assert.equal(f.invitations.getTeamInvitationToken(4, 'other@example.com'), undefined);
  f.invitations.captureTeamInvitation();
  assert.equal(f.invitations.getTeamInvitationToken(4, 'member@example.com'), token);
});

test('tab storage preserves invitations across authentication reloads and removes accepted or expired credentials', () => {
  const f = browser(`/team?invitation=${tokenFor()}`);
  f.invitations.captureTeamInvitation();
  const reloaded = browser('/oauth2/redirect', f.storage);
  assert.equal(reloaded.invitations.hasTeamInvitation(), true);
  reloaded.invitations.clearTeamInvitation(4, 'member@example.com');
  assert.equal(reloaded.invitations.hasTeamInvitation(), false);
  assert.equal(f.storage.size, 0);
  const expired = tokenFor(4, 'member@example.com', Date.now() / 1000 - 1);
  f.storage.set('pendingTeamInvitations', JSON.stringify([{ token: expired }]));
  assert.equal(browser('/team', f.storage).invitations.hasTeamInvitation(), false);
  assert.equal(f.storage.size, 0);
});

test('malformed and expired email links are removed with useful feedback and no accept credential', () => {
  for (const token of ['malformed', 'header.invalid.signature', tokenFor(-1), tokenFor(4, 'member@example.com', 1)]) {
    const f = browser(`/team?invitation=${token}`);
    f.invitations.captureTeamInvitation();
    assert.equal(f.window.location.href, 'https://app.example/team');
    assert.equal(f.invitations.hasTeamInvitation(), false);
    assert.ok(f.invitations.getTeamInvitationLinkError());
    assert.ok(!f.invitations.getTeamInvitationLinkError().includes(token));
  }
});

test('blocked session storage retains an in-memory invitation without leaving it in the URL', () => {
  const f = browser(`/team?invitation=${tokenFor()}`);
  f.window.sessionStorage = { getItem() { throw Error('Blocked'); }, setItem() { throw Error('Blocked'); }, removeItem() { throw Error('Blocked'); } };
  f.invitations.captureTeamInvitation();
  assert.equal(f.invitations.hasTeamInvitation(), true);
  assert.equal(f.window.location.href, 'https://app.example/team');
});

function fixture({ token = tokenFor(), name = 'Design Studio', deniedName = false, rejectAccept = false } = {}) {
  const f = browser(token ? `/team?invitation=${token}` : '/team');
  f.invitations.captureTeamInvitation();
  const calls = [], invalidations = [], successes = [];
  let refreshed = 0, started = false, resolveAccept;
  const response = new Promise(resolve => resolveAccept = resolve);
  const query = { data: undefined, isLoading: true, isError: false };
  const render = renderer('components/team/TeamInvitations.tsx', {
    '../../hooks/useAuth': { useAuth: () => ({ user: { id: 2, email: 'member@example.com' } }) },
    '../../hooks/useToast': { useToast: () => ({ success: message => successes.push(message) }) },
    '../../utils/apiError': load('utils/apiError.ts'),
    '../../utils/teamInvitation': f.invitations,
    'react-router-dom': { useSearchParams: () => [new URLSearchParams(), () => {}] },
    '@tanstack/react-query': {
      useQuery(options) {
        if (!started) {
          started = true;
          options.queryFn().then(data => Object.assign(query, { data, isLoading: false }));
        }
        return query;
      },
      useQueryClient: () => ({
        setQueryData: (key, update) => { query.data = update(query.data); },
        invalidateQueries: key => invalidations.push(key.queryKey[0]),
      }),
    },
    '../../api/teams': { teamsApi: {
      getInvitations: async () => ({ data: [{ id: 8, teamId: 4, email: 'member@example.com', expiresAt: '2027-01-01' }] }),
      getTeam: async id => { calls.push(['name', id]); if (deniedName) throw Error('Access denied'); return { data: { name } }; },
      acceptInvitation: async (...args) => { calls.push(['accept', ...args]); if (rejectAccept) throw { response: { status: 403, data: { error: 'Invitation belongs to another account' } } }; await response; return { data: { name } }; },
    } },
  });
  return { ...f, calls, invalidations, successes, query, resolveAccept,
    render: () => render({ teams: [], onAccepted: async () => { refreshed++; } }), get refreshed() { return refreshed; } };
}

test('invitation cards display team names, hide credentials, submit once, and refresh membership after acceptance', async () => {
  const f = fixture();
  f.render(); await tick();
  let tree = f.render();
  assert.ok(textOf(tree).includes('Design Studio'));
  assert.ok(!textOf(tree).includes('team #4'));
  assert.equal(nodes(tree).filter(node => node.type === 'input' || node.type === 'Input').length, 0);
  assert.ok(!JSON.stringify(tree).includes(f.invitations.getTeamInvitationToken(4, 'member@example.com')));
  const accept = find(tree, node => node.type === 'Button' && textOf(node) === 'Accept Invitation');
  assert.equal(accept.props.disabled, false);
  accept.props.onClick(); accept.props.onClick();
  tree = f.render();
  assert.equal(find(tree, node => node.type === 'Button').props.isLoading, true);
  assert.equal(f.calls.filter(call => call[0] === 'accept').length, 1);
  f.resolveAccept(); await tick();
  tree = f.render();
  assert.equal(f.successes[0], 'You joined Design Studio.');
  assert.equal(f.refreshed, 1);
  assert.equal(f.invitations.hasTeamInvitation(), false);
  assert.ok(find(tree, node => node.props?.role === 'status'));
  assert.ok(!find(tree, node => node.type === 'Button' && textOf(node) === 'Accept Invitation'));
  for (const key of ['my-teams', 'projects', 'my-projects', 'project-members', 'project-assignees']) assert.ok(f.invalidations.includes(key));
});

test('missing or mismatched email links cannot accept another invitation and no manual entry is offered', async () => {
  for (const token of ['', tokenFor(5), tokenFor(4, 'other@example.com')]) {
    const f = fixture({ token });
    f.render(); await tick();
    const tree = f.render();
    const accept = find(tree, node => node.type === 'Button' && textOf(node) === 'Accept Invitation');
    assert.equal(accept.props.disabled, true);
    accept.props.onClick(); await tick();
    assert.equal(f.calls.filter(call => call[0] === 'accept').length, 0);
    assert.ok(!textOf(tree).includes('token'));
  }
});

test('restricted team previews fall back without numeric IDs and backend acceptance errors remain visible', async () => {
  const f = fixture({ deniedName: true, rejectAccept: true });
  f.render(); await tick();
  let tree = f.render();
  assert.ok(textOf(tree).includes('Team invitation'));
  assert.ok(!textOf(tree).includes('#4'));
  find(tree, node => node.type === 'Button').props.onClick(); await tick();
  tree = f.render();
  assert.ok(find(tree, node => node.props?.role === 'alert' && textOf(node).includes('Invitation belongs to another account')));
  assert.equal(f.successes.length, 0);
  assert.equal(f.refreshed, 0);
});

test('password and OAuth sign-in return to the invitation without putting the credential back into the URL', async () => {
  const f = browser(`/team?invitation=${tokenFor()}`);
  f.invitations.captureTeamInvitation();
  const navigations = [];
  const renderLogin = renderer('components/auth/Login.tsx', {
    '../../utils/navigation': { getReturnPage: () => '/dashboard' }, '../../utils/teamInvitation': f.invitations,
    '../../hooks/useAuth': { useAuth: () => ({ login: async () => {} }) },
    '../../hooks/useToast': { useToast: () => ({ success() {}, error() {} }) },
    'react-router-dom': { useNavigate: () => target => navigations.push(target), useLocation: () => ({}), Link: 'Link' },
    'react-hook-form': { useForm: () => ({ register: () => ({}), handleSubmit: callback => () => callback({ username: 'member', password: 'password' }), formState: { errors: {} } }) },
    '@hookform/resolvers/zod': { zodResolver() {} },
  });
  await find(renderLogin(), node => node.type === 'form').props.onSubmit();
  assert.deepEqual(navigations, ['/team']);
  f.window.location.replace = target => navigations.push(target);
  const renderOAuth = renderer('components/auth/OAuth2Redirect.tsx', {
    '../../utils/navigation': { getReturnPage: () => '/dashboard' }, '../../utils/teamInvitation': f.invitations,
    '../../hooks/useAuth': { useAuth: () => ({ handleOAuthRedirect: async () => true }) },
  }, { window: f.window });
  renderOAuth(); await tick();
  assert.deepEqual(navigations, ['/team', '/team']);
  assert.equal(f.invitations.hasTeamInvitation(), true);
});
