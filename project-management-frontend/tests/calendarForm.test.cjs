const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

const tick = () => new Promise(resolve => setImmediate(resolve));
const nodes = node => !node || typeof node !== 'object' ? [] : Array.isArray(node)
  ? node.flatMap(nodes) : [node, ...nodes(node.props?.children)];

async function fixture({ events = [], preferences = new Map(), eventId = '', openForm = true } = {}) {
  const slots = [], requests = [], saves = [], errors = [], pending = new Map(), cache = new Map();
  let index, effects, tree;
  const hooks = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = initial;
      return [slots[slot], value => { slots[slot] = typeof value === 'function' ? value(slots[slot]) : value; }];
    },
    useId: () => 'event-field-' + index++,
    useCallback(callback) { return callback; },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => !Object.is(value, slots[slot][i]))) {
        slots[slot] = dependencies;
        effects.push(callback);
      }
    },
  };
  const context = {
    exports: {}, console,
    require(name) {
      if (name === 'react') return hooks;
      if (name === 'react/jsx-runtime' || name === 'date-fns') return require(name);
      if (name === '../../hooks/usePersistentState') return {
        usePersistentState: (key, initial) => {
          const [value, setValue] = hooks.useState(preferences.has(key) ? preferences.get(key) : initial);
          return [value, next => { preferences.set(key, next); setValue(next); }];
        },
        usePersistentDate: key => {
          const [value, setValue] = hooks.useState(new Date(preferences.get(key) ?? '2026-11-19T10:00:00'));
          return [value, next => { preferences.set(key, next.toISOString()); setValue(next); }];
        },
      };
      if (name === '../../utils/uiPreferences') return { oneOf: () => () => true };
      if (name === '../../utils/profilePicture') return { getProfilePictureUrl: () => undefined };
      if (name === '../../hooks/useAuth') return { useAuth: () => ({ user: { id: 1 } }) };
      if (name === '../../hooks/useToast') return { useToast: () => ({ success() {}, error: message => errors.push(message) }) };
      if (name === 'react-router-dom') return { useSearchParams: () => [new URLSearchParams(eventId ? `eventId=${eventId}` : '')] };
      if (name === '../../hooks/useProjects') return { useProjects: () => ({
        myProjects: [{ id: 42, name: 'Apollo' }, { id: 43, name: 'Orion' }], isLoading: false,
      }) };
      if (name === '../../api') return { __esModule: true, default: { get(url, { signal }) {
        assert.ok(signal);
        requests.push(url);
        return new Promise((resolve, reject) => pending.set(url, { resolve, reject }));
      } } };
      if (name === '../../api/api') return { __esModule: true, default: {
        get: async () => ({ data: events }),
        post: async (url, payload) => { saves.push({ url, payload }); return { data: { ...payload, id: 9, creator: { id: 1 } } }; },
        put: async (url, payload) => { saves.push({ url, payload }); return { data: { ...payload, id: Number(url.split('/').pop()), creator: { id: 1 } } }; },
      } };
      if (name === '@tanstack/react-query') return { useQuery(options) {
        const key = options.queryKey.join(':');
        if (options.enabled && !cache.has(key)) {
          const entry = { isFetching: true, isSuccess: false, isError: false };
          cache.set(key, entry);
          options.queryFn({ signal: new AbortController().signal }).then(data => {
            Object.assign(entry, { data, isFetching: false, isSuccess: true });
          }, () => Object.assign(entry, { isFetching: false, isError: true }));
        }
        return cache.get(key) ?? { isFetching: false, isSuccess: false, isError: false };
      } };
      return new Proxy({ __esModule: true, default: name.split('/').pop() }, { get: (target, key) => target[key] ?? String(key) });
    },
  };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/components/calendar/Calendar.tsx'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText, context);
  const render = () => { index = 0; effects = []; tree = context.exports.default(); effects.forEach(effect => effect()); };
  const find = predicate => nodes(tree).find(predicate);
  const button = text => find(n => n.type === 'Button' && nodes(n).some(child => child.props?.children === text || child.props?.children?.includes?.(text)));
  const field = label => {
    const id = find(n => n.type === 'label' && n.props.children === label).props.htmlFor;
    return find(n => n.type === 'select' && n.props.id === id);
  };
  const change = (label, value) => { field(label).props.onChange({ target: { value } }); render(); };
  render(); await tick(); render();
  if (openForm) {
    button('Add Event').props.onClick(); render();
    find(n => n.type === 'Input' && n.props.label === 'Event Title').props.onChange({ target: { value: 'Planning' } }); render();
  }
  return {
    requests, saves, errors, field, change, render, find,
    get tree() { return tree; },
    submit: () => (button('Update Event') ?? button('Create Event')).props.onClick(),
    async users(id, data) { pending.get(`/users/project/${id}/assignees`).resolve({ data }); await tick(); render(); },
    async fail(id) { pending.get(`/users/project/${id}/assignees`).reject(Error('Forbidden')); await tick(); render(); },
  };
}

test('calendar events allow omitted associations and show project names', async () => {
  const f = await fixture();
  assert.deepEqual(f.requests, []);
  assert.equal(f.field('Assigned User (Optional)').props.disabled, true);
  assert.ok(nodes(f.field('Project (Optional)')).some(n => n.type === 'option' && n.props.children === 'Apollo' && n.props.value === 42));
  await f.submit();
  assert.equal(f.saves[0].url, '/calendar');
  assert.equal('projectId' in f.saves[0].payload, false);
  assert.equal('assignedUserId' in f.saves[0].payload, false);
});

test('calendar loads eligible members by name and submits numeric IDs', async () => {
  const f = await fixture();
  f.change('Project (Optional)', '42');
  assert.deepEqual(f.requests, ['/users/project/42/assignees']);
  assert.equal(f.field('Assigned User (Optional)').props.disabled, true);
  await f.users(42, [{ id: 7, firstName: 'Ada', lastName: 'Lovelace', username: 'ada' }]);
  assert.ok(nodes(f.field('Assigned User (Optional)')).some(n => n.type === 'option' && n.props.value === 7 && n.props.children.join('').includes('Ada Lovelace')));
  f.change('Assigned User (Optional)', '7');
  await f.submit();
  assert.equal(f.saves[0].payload.projectId, 42);
  assert.equal(f.saves[0].payload.assignedUserId, 7);
});

test('changing projects clears the assignee and ignores late responses', async () => {
  const f = await fixture();
  f.change('Project (Optional)', '42');
  f.change('Project (Optional)', '43');
  await f.users(43, [{ id: 8, firstName: 'Grace', lastName: 'Hopper', username: 'grace' }]);
  f.change('Assigned User (Optional)', '8');
  await f.users(42, [{ id: 7, firstName: 'Ada', lastName: 'Lovelace', username: 'ada' }]);
  assert.ok(!nodes(f.field('Assigned User (Optional)')).some(n => n.type === 'option' && n.props.value === 7));
  f.change('Project (Optional)', '42');
  assert.equal(f.field('Assigned User (Optional)').props.value, '');
  f.change('Project (Optional)', '');
  await f.submit();
  assert.equal('assignedUserId' in f.saves[0].payload, false);
});

test('failed or empty member lists still allow an unassigned event', async () => {
  for (const failed of [false, true]) {
    const f = await fixture();
    f.change('Project (Optional)', '42');
    if (failed) await f.fail(42); else await f.users(42, []);
    await f.submit();
    assert.equal(f.saves[0].payload.projectId, 42);
    assert.equal('assignedUserId' in f.saves[0].payload, false);
  }
});

test('an ineligible assignee is blocked before sending the event', async () => {
  const f = await fixture();
  f.change('Project (Optional)', '42');
  await f.users(42, []);
  f.change('Assigned User (Optional)', '999');
  await f.submit();
  assert.equal(f.saves.length, 0);
  assert.equal(f.errors.length, 1);
});

const calendarEvent = (id, title, eventDate, type = 'custom') => ({ id, title, eventDate, type });
const eventSection = f => f.find(n => n.props?.className === 'border-t border-gray-200 dark:border-gray-700 pt-6');
const eventTitles = f => nodes(eventSection(f)).filter(n => n.type === 'h4').map(n => n.props.children);
const clickCalendarEvent = (f, title) => {
  f.find(n => n.type === 'div' && n.props.onClick && n.props.className?.includes('text-white')
    && nodes(n).some(child => child.props?.children === title)).props.onClick({ stopPropagation() {} });
  f.render();
};

test('clicking a month event selects its date, renders sorted events and persists across refresh', async () => {
  const events = [
    calendarEvent(1, 'Later', '2026-11-20T17:00:00'),
    calendarEvent(2, 'Early', '2026-11-20T00:30:00'),
    calendarEvent(3, 'Another day', '2026-11-21T09:00:00'),
  ];
  const preferences = new Map();
  const f = await fixture({ events, preferences, openForm: false });
  assert.deepEqual(eventTitles(f), []);
  clickCalendarEvent(f, 'Later');
  assert.deepEqual(eventTitles(f), ['Early', 'Later']);
  assert.equal(f.find(n => n.type === 'Modal' && n.props.title === 'Event Details').props.isOpen, true);
  assert.ok(!nodes(eventSection(f)).some(n => n.props?.children === 'No events scheduled'));
  const refreshed = await fixture({ events, preferences, openForm: false });
  assert.deepEqual(eventTitles(refreshed), ['Early', 'Later']);
});

test('type filtering stays consistent between the calendar and selected date list', async () => {
  const f = await fixture({ openForm: false, events: [
    calendarEvent(1, 'Meeting', '2026-11-19T14:00:00', 'meeting'),
    calendarEvent(2, 'Custom', '2026-11-19T08:00:00'),
  ] });
  assert.deepEqual(eventTitles(f), ['Custom', 'Meeting']);
  const filter = () => f.find(n => n.type === 'select' && n.props.value === 'all');
  filter().props.onChange({ target: { value: 'meeting' } }); f.render();
  assert.deepEqual(eventTitles(f), ['Meeting']);
  f.find(n => n.type === 'select' && n.props.value === 'meeting').props.onChange({ target: { value: 'task' } }); f.render();
  assert.deepEqual(eventTitles(f), []);
  assert.ok(nodes(eventSection(f)).some(n => n.props?.children === 'No events scheduled'));
});

test('week day selection and month navigation update the list date', async () => {
  const preferences = new Map([['calendar.view', 'week']]);
  const f = await fixture({ preferences, openForm: false, events: [
    calendarEvent(1, 'Friday', '2026-11-20T10:00:00'),
    calendarEvent(2, 'December', '2026-12-20T10:00:00'),
  ] });
  f.find(n => n.type === 'div' && n.props.onClick && nodes(n.props.children?.[0]).some(child => child.props?.children === '20')).props.onClick();
  f.render();
  assert.deepEqual(eventTitles(f), ['Friday']);
  f.find(n => n.type === 'button' && nodes(n).some(child => child.type === 'ChevronRight')).props.onClick();
  f.render();
  assert.deepEqual(eventTitles(f), ['December']);
  const refreshed = await fixture({ preferences, openForm: false, events: [calendarEvent(2, 'December', '2026-12-20T10:00:00')] });
  assert.deepEqual(eventTitles(refreshed), ['December']);
});

test('deep-linked events synchronize the selected date after asynchronous loading', async () => {
  const f = await fixture({ eventId: '7', openForm: false, events: [calendarEvent(7, 'Linked event', '2026-12-05T09:00:00')] });
  f.render();
  assert.deepEqual(eventTitles(f), ['Linked event']);
  assert.equal(f.find(n => n.type === 'Modal' && n.props.title === 'Event Details').props.isOpen, true);
});

test('new events scheduled on another date immediately appear in the Events section', async () => {
  const f = await fixture();
  f.find(n => n.type === 'input' && n.props.type === 'date').props.onChange({ target: { value: '2026-12-05' } });
  f.render();
  await f.submit(); f.render();
  assert.deepEqual(eventTitles(f), ['Planning']);
});

const editEvent = (f, id) => {
  const card = nodes(eventSection(f)).find(n => n.type === 'Card' && n.key === String(id));
  nodes(card).find(n => n.type === 'Button' && nodes(n).some(child => child.type === 'Edit')).props.onClick({ stopPropagation() {} });
  f.render();
};

test('the rendered Add and Edit modals both contain named dropdowns and no manual ID inputs', async () => {
  const event = { ...calendarEvent(1, 'Existing', '2026-11-19T10:00:00'), projectId: 42, assignedUserId: 7, creator: { id: 1 } };
  const f = await fixture({ events: [event] });
  const assertDropdowns = title => {
    const modal = f.find(n => n.type === 'Modal' && n.props.title === title);
    assert.equal(modal.props.isOpen, true);
    assert.equal(nodes(modal).filter(n => n.type === 'select' && n.props.id).length, 2);
    assert.ok(!nodes(modal).some(n => n.type === 'Input' && /ID/.test(n.props.label)));
    assert.ok(nodes(f.field('Project (Optional)')).some(n => n.type === 'option' && n.props.children === 'Apollo'));
  };
  assertDropdowns('Add New Event');
  editEvent(f, 1);
  assertDropdowns('Edit Event');
  assert.equal(f.field('Project (Optional)').props.value, '42');
  assert.equal(f.field('Assigned User (Optional)').props.value, '7');
  assert.deepEqual(f.requests, ['/users/project/42/assignees']);
  await f.users(42, [{ id: 7, firstName: 'Ada', lastName: 'Lovelace', username: 'ada' }]);
  assert.ok(nodes(f.field('Assigned User (Optional)')).some(n => n.type === 'option' && n.props.value === 7 && n.props.children.join('').includes('Ada Lovelace')));
  await f.submit();
  assert.equal(f.saves[0].url, '/calendar/1');
  assert.equal(f.saves[0].payload.projectId, 42);
  assert.equal(f.saves[0].payload.assignedUserId, 7);
  f.render();
  editEvent(f, 1);
  assert.equal(f.field('Project (Optional)').props.value, '42');
  assert.equal(f.field('Assigned User (Optional)').props.value, '7');
});

test('switching the project in Edit replaces eligible assignees and submits the new IDs', async () => {
  const f = await fixture({ openForm: false, events: [
    { ...calendarEvent(1, 'Existing', '2026-11-19T10:00:00'), projectId: 42, assignedUserId: 7, creator: { id: 1 } },
  ] });
  editEvent(f, 1);
  f.change('Project (Optional)', '43');
  assert.equal(f.field('Assigned User (Optional)').props.value, '');
  assert.equal(f.field('Assigned User (Optional)').props.disabled, true);
  await f.users(43, [{ id: 8, firstName: 'Grace', lastName: 'Hopper', username: 'grace' }]);
  await f.users(42, [{ id: 7, firstName: 'Ada', lastName: 'Lovelace', username: 'ada' }]);
  assert.ok(!nodes(f.field('Assigned User (Optional)')).some(n => n.type === 'option' && n.props.value === 7));
  f.change('Assigned User (Optional)', '8');
  await f.submit();
  assert.equal(f.saves[0].payload.projectId, 43);
  assert.equal(f.saves[0].payload.assignedUserId, 8);
});

test('Events section uses legend colors for every type regardless of stored color or priority', async () => {
  const colors = { task: 'bg-blue-500', project: 'bg-purple-500', custom: 'bg-teal-500', meeting: 'bg-pink-500' };
  const events = Object.keys(colors).map((type, i) => ({
    ...calendarEvent(i + 1, type, '2026-11-19T10:00:00', type), priority: 'URGENT', color: 'bg-red-500',
  }));
  const f = await fixture({ events, openForm: false });
  for (const [type, color] of Object.entries(colors)) {
    const card = nodes(eventSection(f)).find(n => n.type === 'Card' && nodes(n).some(child => child.type === 'h4' && child.props.children === type));
    assert.ok(nodes(card).some(n => n.props?.className === `${color} h-10 w-10 rounded-lg flex items-center justify-center`));
    assert.ok(nodes(eventSection(f)).some(n => n.props?.className === `h-3 w-3 rounded-full ${color} mr-1`));
  }
});

test('a newly created event retains its associations when immediately opened for editing', async () => {
  const f = await fixture();
  f.change('Project (Optional)', '42');
  await f.users(42, [{ id: 7, firstName: 'Ada', lastName: 'Lovelace', username: 'ada' }]);
  f.change('Assigned User (Optional)', '7');
  await f.submit(); f.render();
  editEvent(f, 9);
  assert.equal(f.field('Project (Optional)').props.value, '42');
  assert.equal(f.field('Assigned User (Optional)').props.value, '7');
});
