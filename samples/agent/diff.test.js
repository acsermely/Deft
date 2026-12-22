import { test, assert } from '/_barebone/v1/test.js';
import { diffLines } from './diff.js';

const lines = (n, f = (i) => `line ${i}`) => Array.from({ length: n }, (_, i) => f(i)).join('\n');
const changes = (rows) => rows.filter((r) => r.k === '-' || r.k === '+').map((r) => r.k + r.t).join('|');

test('a small change shows with three lines around it', () => {
  const rows = diffLines(lines(20), lines(20, (i) => (i === 10 ? 'new' : `line ${i}`)));
  assert.equal(changes(rows), '-line 10|+new');
  assert.equal(rows.filter((r) => r.k === ' ').length, 6);
  assert.equal(rows[0].t, '7 unchanged lines');
  assert.equal(rows.at(-1).t, '6 unchanged lines');
});

test('one changed line in a long file is shown', () => {
  assert.equal(changes(diffLines(lines(5000), lines(5000, (i) => (i === 4000 ? 'new' : `line ${i}`)))), '-line 4000|+new');
});

test('two changes far apart in a long file are both shown', () => {
  const after = lines(1900, (i) => (i === 5 || i === 1890 ? `new ${i}` : `line ${i}`));
  assert.equal(changes(diffLines(lines(1900), after)), '-line 5|+new 5|-line 1890|+new 1890');
});

test('added, removed and repeated lines', () => {
  assert.equal(changes(diffLines('', 'a\nb')), '+a|+b');
  assert.equal(changes(diffLines('a\nb', '')), '-a|-b');
  assert.equal(changes(diffLines('a\na', 'a\na\na')), '+a');
  assert.equal(diffLines('a', 'a').length, 1);
});

test('what does not fit is counted, on both sides', () => {
  const rows = diffLines(lines(9000, (i) => `old ${i}`), lines(9000, (i) => `new ${i}`));
  assert.equal(rows.filter((r) => r.k === '-').length > 0, true);
  assert.equal(rows.filter((r) => r.k === '+').length > 0, true);
  const hidden = rows.filter((r) => /more .*lines not shown/.test(r.t)).reduce((n, r) => n + parseInt(r.t, 10), 0);
  assert.equal(hidden + changes(rows).split('|').length, 18000);
});
