const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function resolver(apiBaseUrl) {
  const source = fs.readFileSync(path.join(__dirname, '../src/utils/profilePicture.ts'), 'utf8')
    .replace('import.meta.env.VITE_API_URL', JSON.stringify(apiBaseUrl) ?? 'undefined');
  const context = { exports: {}, Date: { now: () => 123 } };
  vm.runInNewContext(ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText, context);
  return context.exports.getProfilePictureUrl;
}

const resolve = resolver();
const google = 'https://lh3.googleusercontent.com/a/avatar?sz=128&token=a%2Fb';
const github = 'https://avatars.githubusercontent.com/u/7?v=4&s=96';

test('uploaded images take priority over OAuth2 pictures and legacy paths', () => {
  assert.equal(resolve({ profilePictureFileName: 'manual.png', profilePictureUrl: google, profilePicturePath: '/uploads/old.png' }),
    'http://localhost:8080/api/users/profile-picture/manual.png?t=123');
});

test('Google and GitHub provider URLs retain their exact query parameters', () => {
  for (const url of [google, github, google + '#photo', '//avatars.githubusercontent.com/u/7?v=4']) {
    assert.equal(resolve({ profilePictureUrl: url }), url);
  }
});

test('missing pictures resolve to the existing avatar fallback', () => {
  for (const user of [undefined, null, {}, { profilePictureFileName: null, profilePictureUrl: null }]) {
    assert.equal(resolve(user), null);
  }
});

test('provider pictures take priority over legacy paths and follow manual removal', () => {
  assert.equal(resolve({ profilePictureFileName: null, profilePictureUrl: github, profilePicturePath: '/old.png' }), github);
  assert.equal(resolve({ profilePicturePath: '/uploads/old.png?version=1' }), 'http://localhost:8080/uploads/old.png?version=1');
});

test('backend image endpoints honor the configured API base without duplicating paths', () => {
  const custom = resolver('https://api.example.test/api/');
  assert.equal(custom({ profilePictureFileName: 'manual.png' }), 'https://api.example.test/api/users/profile-picture/manual.png?t=123');
  assert.equal(custom({ profilePictureUrl: '/api/users/profile-picture/photo.png?v=1' }), 'https://api.example.test/api/users/profile-picture/photo.png?v=1');
  assert.equal(custom({ profilePictureUrl: google }), google);
});

function pictureFixture(initialUser) {
  let user = initialUser;
  let index = 0;
  let pending = [];
  let dirty = true;
  let tree;
  const slots = [];
  const calls = [];
  const hooks = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = initial;
      return [slots[slot], next => {
        const value = typeof next === 'function' ? next(slots[slot]) : next;
        if (!Object.is(value, slots[slot])) { slots[slot] = value; dirty = true; }
      }];
    },
    useRef(value) { const slot = index++; return slots[slot] ??= { current: value }; },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => !Object.is(value, slots[slot][i]))) {
        slots[slot] = dependencies;
        pending.push(callback);
      }
    },
  };
  const context = {
    exports: {},
    require(name) {
      if (name === 'react') return hooks;
      if (name === 'react/jsx-runtime') return require(name);
      if (name === '../../utils/profilePicture') return { getProfilePictureUrl: resolve };
      if (name === '../../hooks/useAuth') return { useAuth: () => ({ user, refreshUser: async () => { calls.push('refresh'); } }) };
      if (name === '../../hooks/useToast') return { useToast: () => ({ success() {}, error() {} }) };
      if (name === '../../api/users') return { usersApi: {
        async uploadProfilePicture(file) { calls.push(['upload', file]); user = { ...user, profilePictureFileName: 'manual.png' }; },
        async deleteProfilePicture() { calls.push('delete'); user = { ...user, profilePictureFileName: null }; },
      } };
      if (name === '../common/Button') return { __esModule: true, default: 'Button' };
      if (name === '../common/Modal') return { __esModule: true, default: 'Modal' };
      return new Proxy({}, { get: (target, key) => String(key) });
    },
  };
  const source = fs.readFileSync(path.join(__dirname, '../src/components/profile/ProfilePicture.tsx'), 'utf8');
  vm.runInNewContext(ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  return {
    calls,
    setUser(value) { user = value; },
    get tree() { return tree; },
    render() {
      dirty = true;
      let renders = 0;
      while (dirty) {
        assert.ok(++renders < 10);
        index = 0;
        pending = [];
        dirty = false;
        tree = context.exports.default();
        for (const effect of pending) effect();
      }
    },
  };
}

function nodes(node) {
  if (!node || typeof node !== 'object') return [];
  if (Array.isArray(node)) return node.flatMap(nodes);
  return [node, ...nodes(node.props?.children)];
}

function button(tree, label) {
  return nodes(tree).find(node => node.type === 'Button' && [].concat(node.props.children).includes(label));
}

test('ProfilePicture reacts to provider URL changes and only offers Remove for manual uploads', () => {
  const f = pictureFixture({ username: 'oauth-user', firstName: 'OAuth', lastName: 'User', profilePictureUrl: google });
  f.render();
  assert.equal(nodes(f.tree).find(node => node.type === 'img').props.src, google);
  assert.equal(button(f.tree, 'Remove'), undefined);
  f.setUser({ username: 'oauth-user', profilePictureUrl: github });
  f.render();
  assert.equal(nodes(f.tree).find(node => node.type === 'img').props.src, github);
  f.setUser({ username: 'oauth-user', profilePictureUrl: github, profilePictureFileName: 'manual.png' });
  f.render();
  assert.equal(nodes(f.tree).find(node => node.type === 'img').props.src, 'http://localhost:8080/api/users/profile-picture/manual.png?t=123');
  assert.ok(button(f.tree, 'Remove'));
});

test('manual upload and delete retain their existing API and user refresh flow', async () => {
  const f = pictureFixture({ username: 'oauth-user', profilePictureUrl: google });
  f.render();
  const file = { type: 'image/png', size: 100 };
  await nodes(f.tree).find(node => node.type === 'input').props.onChange({ target: { files: [file] } });
  f.render();
  assert.ok(button(f.tree, 'Remove'));
  await button(f.tree, 'Delete Picture').props.onClick();
  f.render();
  assert.deepEqual(f.calls, [['upload', file], 'refresh', 'delete', 'refresh']);
  assert.equal(nodes(f.tree).find(node => node.type === 'img').props.src, google);
  assert.equal(button(f.tree, 'Remove'), undefined);
});

test('ProfilePicture displays initials without a picture and after an image failure', () => {
  const f = pictureFixture({ username: 'default-user', firstName: 'Default', lastName: 'User' });
  f.render();
  assert.equal(nodes(f.tree).some(node => node.type === 'img'), false);
  assert.ok(nodes(f.tree).some(node => node.type === 'span' && node.props.children === 'DU'));
  f.setUser({ username: 'default-user', firstName: 'Default', lastName: 'User', profilePictureUrl: google });
  f.render();
  nodes(f.tree).find(node => node.type === 'img').props.onError();
  f.render();
  assert.equal(nodes(f.tree).some(node => node.type === 'img'), false);
});
