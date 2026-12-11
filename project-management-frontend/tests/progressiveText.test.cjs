const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function fixture(reducedMotion = false) {
  let time = 0;
  let index = 0;
  let timerId = 0;
  let dirty = false;
  let pending = [];
  const slots = [];
  const timers = new Map();
  const same = (left, right) => left && left.length === right.length && left.every((value, i) => Object.is(value, right[i]));
  const react = {
    useMemo(callback, dependencies) {
      const slot = index++;
      if (!same(slots[slot]?.dependencies, dependencies)) slots[slot] = { dependencies, value: callback() };
      return slots[slot].value;
    },
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = initial;
      return [slots[slot], next => { slots[slot] = next; dirty = true; }];
    },
    useEffect(callback, dependencies) {
      const slot = index++;
      if (!same(slots[slot]?.dependencies, dependencies)) {
        const previous = slots[slot];
        slots[slot] = { dependencies };
        pending.push(() => { previous?.cleanup?.(); slots[slot].cleanup = callback(); });
      }
    },
  };
  const context = {
    exports: {}, require: name => { assert.equal(name, 'react'); return react; },
    window: { matchMedia: () => ({ matches: reducedMotion }) },
    performance: { now: () => time },
    setTimeout: (callback, delay) => { const id = ++timerId; timers.set(id, { callback, due: time + delay }); return id; },
    clearTimeout: id => timers.delete(id),
  };
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/hooks/useProgressiveText.ts'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText, context);
  return {
    ...context.exports,
    render(content, version = content) {
      let result;
      let renders = 0;
      do {
        assert.ok(++renders < 8);
        index = 0; dirty = false; pending = [];
        result = context.exports.useProgressiveText(content, version);
        for (const effect of pending) effect();
      } while (dirty);
      return result;
    },
    advance(milliseconds) {
      time += milliseconds;
      for (const [id, timer] of [...timers]) {
        if (timer.due <= time) { timers.delete(id); timer.callback(); }
      }
    },
    unmount() { for (const slot of slots) slot?.cleanup?.(); },
    get timerCount() { return timers.size; },
  };
}

test('word groups preserve exact Markdown, Unicode and whitespace without revealing partial words', () => {
  const f = fixture();
  const answer = '  ## Project plan\n\n- **Review** the café notes.\n- Share [the update](https://example.test).\n\n```ts\nconst done = true;\n```\n';
  const steps = f.wordRevealSteps(answer);
  assert.ok(steps.length > 1);
  assert.equal(steps.at(-1), answer.length);
  assert.ok(answer.slice(0, steps[0]).split(/\s+/).filter(Boolean).length >= 3);
  for (const end of steps.slice(0, -1)) assert.ok(/\s/.test(answer[end - 1]));
  let previous = 0;
  assert.equal(steps.map(end => { const group = answer.slice(previous, end); previous = end; return group; }).join(''), answer);
});

test('long answers have at most 100 groups and complete within four seconds including delayed timers', () => {
  const f = fixture();
  const answer = Array.from({ length: 10_000 }, (_, i) => `word${i}`).join(' ');
  assert.ok(f.wordRevealSteps(answer).length <= 100);
  const first = f.render(answer);
  assert.equal(first.isRevealing, true);
  assert.ok(first.text.length < answer.length);
  f.advance(80);
  assert.ok(f.render(answer).text.length > first.text.length);
  f.advance(3920);
  assert.equal(f.render(answer).text, answer);
  assert.equal(f.render(answer).isRevealing, false);
  assert.equal(f.timerCount, 0);
});

test('new reply identity restarts identical text and closing or switching cancels the old reveal', () => {
  const f = fixture();
  const answer = 'one two three four five six seven eight nine ten';
  const firstReply = {};
  const initial = f.render(answer, firstReply);
  f.advance(4000);
  assert.equal(f.render(answer, firstReply).text, answer);
  assert.equal(f.render(answer, {}).text, initial.text);
  f.render(null, null);
  assert.equal(f.timerCount, 0);
  f.render(answer, {});
  f.unmount();
  assert.equal(f.timerCount, 0);
});

test('reduced motion and whitespace-only answers render immediately without timers', () => {
  const f = fixture(true);
  const answer = 'A complete answer appears immediately for reduced motion.';
  assert.equal(f.render(answer).text, answer);
  assert.equal(f.render(answer).isRevealing, false);
  assert.equal(f.timerCount, 0);
  const normal = fixture();
  assert.equal(normal.render(' \n\t').text, ' \n\t');
  assert.equal(normal.render(' \n\t').isRevealing, false);
});
