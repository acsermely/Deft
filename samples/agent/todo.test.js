import { test, assert } from '/_barebone/v1/test.js';
import { checkTodos, todoReport } from './todo.js';

const fails = (fn, part) => { try { fn(); } catch (e) { assert.equal(e.message.includes(part), true, e.message); return; } throw new Error(`expected: ${part}`); };

test('a valid list comes back trimmed, in order', () => {
  const rows = checkTodos([{ content: ' Read docs ', status: 'completed' }, { content: 'Write game', status: 'in_progress' }, { content: 'Test', status: 'pending' }]);
  assert.equal(rows.map((r) => r.content).join('|'), 'Read docs|Write game|Test');
});

test('an empty list is allowed (it clears the plan)', () => {
  assert.equal(checkTodos([]).length, 0);
  assert.equal(todoReport([]), 'Todo: 0 done, 0 in progress, 0 pending.');
});

test('todos must be a list of objects', () => {
  fails(() => checkTodos('step one'), 'todos must be a list');
  fails(() => checkTodos(['step']), 'todo 1: must be an object');
});

test('content must be text, not empty, and at most 200 characters', () => {
  fails(() => checkTodos([{ content: '  ', status: 'pending' }]), 'todo 1: content is empty');
  fails(() => checkTodos([{ status: 'pending' }]), 'todo 1: content is empty');
  fails(() => checkTodos([{ content: 'a', status: 'pending' }, { content: 'x'.repeat(201), status: 'pending' }]), 'todo 2: content is longer');
});

test('status must be one of the three words', () => {
  fails(() => checkTodos([{ content: 'a', status: 'done' }]), 'status must be pending, in_progress or completed');
});

test('only one todo may be in progress, and at most 30', () => {
  fails(() => checkTodos([{ content: 'a', status: 'in_progress' }, { content: 'b', status: 'in_progress' }]), 'Only one todo');
  const many = Array.from({ length: 31 }, (_, i) => ({ content: `s${i}`, status: 'pending' }));
  fails(() => checkTodos(many), 'At most 30');
});

test('the report is one summary line, then one line per todo with a mark', () => {
  const out = todoReport(checkTodos([{ content: 'Plan', status: 'completed' }, { content: 'Build', status: 'in_progress' }, { content: 'Ship', status: 'pending' }]));
  assert.equal(out, 'Todo: 1 done, 1 in progress, 1 pending.\n[x] Plan\n[~] Build\n[ ] Ship');
});
