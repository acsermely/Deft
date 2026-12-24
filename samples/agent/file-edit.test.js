import { test, assert } from '/_barebone/v1/test.js';
import { runEdit, editList, editSummary, planEditText } from './file-edit.js';

// A fake file system: one text per path. `exact` is the bridge's own single replace, which must give the same result.
const fakeIO = (files) => {
  const log = [];
  return {
    log,
    files,
    read: async (p) => (p in files ? files[p] : null),
    write: async (p, t) => { log.push(['write', p]); files[p] = t; },
    exact: async (p, oldText, newText, all) => {
      log.push(['exact', p]);
      const n = files[p].split(oldText).length - 1;
      files[p] = files[p].split(oldText).join(all ? newText : newText);
      return n;
    },
  };
};

test('one exact edit uses the bridge replace, and saves once', async () => {
  const io = fakeIO({ 'a.txt': 'one\ntwo\n' });
  const r = await runEdit(io, 'a.txt', { old_text: 'two', new_text: 'TWO' }, 'write');
  assert.equal(io.files['a.txt'], 'one\nTWO\n');
  assert.equal(io.log.length, 1);
  assert.equal(io.log[0][0], 'exact');
  assert.equal(r.replacements, 1);
});

test('a loose match saves the whole text once, with the other bytes kept', async () => {
  const io = fakeIO({ 'a.txt': 'x\r\na  \r\nb\r\n' });
  await runEdit(io, 'a.txt', { old_text: 'a\nb', new_text: 'A\nB' }, 'write');
  assert.equal(io.files['a.txt'], 'x\r\nA\r\nB\r\n');
  assert.equal(io.log[0][0], 'write');
});

test('a batch with a failing second edit saves nothing, and the error names it', async () => {
  const io = fakeIO({ 'a.txt': 'alpha\nbeta\n' });
  let message = '';
  try {
    await runEdit(io, 'a.txt', { edits: [{ old_text: 'alpha', new_text: 'A' }, { old_text: 'gamma', new_text: 'G' }] }, 'write');
  } catch (e) { message = e.message; }
  assert.equal(io.files['a.txt'], 'alpha\nbeta\n');
  assert.equal(io.log.length, 0);
  assert.equal(message.startsWith('a.txt: edit 2 of 2 failed, so nothing was saved: old_text was not found.'), true, message);
});

test('a batch applies in order and saves once', async () => {
  const io = fakeIO({ 'a.txt': 'one\ntwo\nthree\n' });
  const r = await runEdit(io, 'a.txt', { edits: [{ old_text: 'one', new_text: '1' }, { old_text: 'two', new_text: '2' }] }, 'write');
  assert.equal(io.files['a.txt'], '1\n2\nthree\n');
  assert.equal(io.log.length, 1);
  assert.equal(r.edits, 2);
  assert.equal(r.replacements, 2);
});

test('the top-level pair and edits together: the pair comes first', () => {
  const list = editList({ old_text: 'a', new_text: 'b', edits: [{ old_text: 'c', new_text: 'd', replace_all: true }] });
  assert.equal(list.map((e) => e.old_text).join(''), 'ac');
  assert.equal(list[1].replace_all, true);
});

test('argument errors are readable', () => {
  assert.throws(() => editList({ old_text: 'a' }), 'Missing argument: new_text');
  assert.throws(() => editList({ new_text: 'a' }), 'Missing argument: old_text');
  assert.throws(() => editList({}), 'Missing argument');
  assert.throws(() => editList({ edits: [] }), 'non-empty list');
  assert.throws(() => editList({ edits: Array.from({ length: 51 }, () => ({ old_text: 'a', new_text: 'b' })) }), 'Too many edits');
  assert.throws(() => editList({ edits: [{ old_text: 'a', new_text: 'b' }, { old_text: 'c' }] }), 'edit 2: Missing argument: new_text');
});

test('editing a file that does not exist says to use write', async () => {
  const io = fakeIO({});
  let message = '';
  try { await runEdit(io, 'new.txt', { old_text: 'a', new_text: 'b' }, 'write'); } catch (e) { message = e.message; }
  assert.equal(message, 'new.txt does not exist. To create a file, use write.');
});

test('the planner returns the new text without saving', () => {
  const plan = planEditText('keep\nchange\n', 'a.txt', { old_text: 'change', new_text: 'changed' }, 'write');
  assert.equal(plan.text, 'keep\nchanged\n');
});

test('the summary says what was matched loosely', () => {
  assert.equal(editSummary('a.txt', { replacements: 1, edits: 1, tiers: [0] }), 'Replaced 1 occurrence(s) in a.txt');
  assert.equal(editSummary('a.txt', { replacements: 3, edits: 2, tiers: [0, 2] }), 'Replaced 3 occurrence(s) in a.txt with 2 edits (matched trailing spaces; the rest of the file was left as it was)');
});
