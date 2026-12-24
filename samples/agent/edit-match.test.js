import { test, assert } from '/_barebone/v1/test.js';
import { applyOne, applyEdits, closestLines } from './edit-match.js';

const one = (text, oldText, newText, extra = {}) => applyOne(text, { old_text: oldText, new_text: newText, ...extra });
const fails = (fn, part) => assert.throws(fn, `expected an error containing: ${part}`);
const message = (fn) => { try { fn(); } catch (e) { return e.message; } return ''; };

test('exact match replaces the one occurrence and reports tier 0', () => {
  const r = one('alpha\nbeta\ngamma\n', 'beta', 'BETA');
  assert.equal(r.text, 'alpha\nBETA\ngamma\n');
  assert.equal(r.tier, 0);
  assert.equal(r.count, 1);
});

test('two exact matches are an error that names the lines', () => {
  const m = message(() => one('x\nfoo\ny\nfoo\n', 'foo', 'bar'));
  assert.equal(/found 2 times, at lines 2, 4/.test(m), true, m);
  assert.equal(/replace_all/.test(m), true, m);
});

test('replace_all changes every exact match', () => {
  const r = one('foo a foo b foo', 'foo', 'x', { replace_all: true });
  assert.equal(r.text, 'x a x b x');
  assert.equal(r.count, 3);
});

test('CRLF file: the match finds LF text, and the file keeps CRLF and its other bytes', () => {
  const r = one('x\r\na\r\nb\r\ny\r\n', 'a\nb', 'A\nB');
  assert.equal(r.text, 'x\r\nA\r\nB\r\ny\r\n');
  assert.equal(r.tier, 1);
});

test('a missing final newline stays missing', () => {
  assert.equal(one('a\r\nb', 'a\nb', 'c\nd').text, 'c\r\nd');
  assert.equal(one('one\ntwo', 'two', 'three').text, 'one\nthree');
});

test('smart quotes and dashes match straight text; new_text is used as given', () => {
  const r = one('say \u201chi\u201d \u2014 now', 'say "hi" - now', 'say "bye"');
  assert.equal(r.text, 'say "bye"');
  assert.equal(r.tier, 1);
});

test('unusual spaces match ordinary spaces', () => {
  const r = one('a\u00a0\u00a0b = 1', 'a  b = 1', 'a b = 2');
  assert.equal(r.text, 'a b = 2');
  assert.equal(r.tier, 1);
});

test('trailing spaces in the file are ignored, and the lines are replaced', () => {
  const r = one('foo  \nbar\t\nbaz\n', 'foo\nbar', 'x\ny');
  assert.equal(r.text, 'x\ny\nbaz\n');
  assert.equal(r.tier, 2);
});

test('a uniform indentation difference matches, and new_text is re-indented by it', () => {
  const file = 'class A {\n    run() {\n        go();\n    }\n}\n';
  const r = one(file, 'run() {\n    go();\n}', 'run() {\n    stop();\n}');
  assert.equal(r.text, 'class A {\n    run() {\n        stop();\n    }\n}\n');
  assert.equal(r.tier, 3);
});

test('old_text indented more than the file is re-indented in the other direction', () => {
  const r = one('  a();\n  b();\n', '    a();\n    b();', '    c();');
  assert.equal(r.text, '  c();\n');
  assert.equal(r.tier, 3);
});

test('a loose tier with two matches is an error, not a guess', () => {
  const m = message(() => one('f  \ng\nf \ng\n', 'f\ng', 'h'));
  assert.equal(/found 2 times/.test(m), true, m);
  assert.equal(one('f  \ng\nf \ng\n', 'f\ng', 'h', { replace_all: true }).text, 'h\nh\n');
});

test('a whole-line match on a loose tier keeps the line ending: old ends in a newline, new does not', () => {
  assert.equal(one('a\nb  \nc\n', 'b\n', 'B').text, 'a\nB\nc\n');
  assert.equal(one('a\nb  \nc\n', 'b\n', 'B\n').text, 'a\nB\nc\n');
});

test('deleting whole lines on a loose tier leaves no blank line', () => {
  assert.equal(one('a\nb  \nc\n', 'b\n', '').text, 'a\nc\n');
});

test('an exact edit is literal: old b-newline with new B joins the next line', () => {
  assert.equal(one('a\nb\nc\n', 'b\n', 'B').text, 'a\nBc\n');
});

test('not found: names the closest lines with numbers, at most 12, each cut to 200 characters', () => {
  const text = Array.from({ length: 30 }, (_, i) => `function handler${i}(event) { return event.value + ${i}; }`).join('\n');
  const m = message(() => one(text, 'function handler(event) { return event.value; }', 'x'));
  assert.equal(m.startsWith('old_text was not found.'), true, m);
  const rows = m.split('\n').filter((l) => /^ {2}\d+\| /.test(l));
  assert.equal(rows.length > 0 && rows.length <= 12, true, `rows: ${rows.length}`);
  assert.equal(rows.every((l) => l.length <= 'ffff| '.length + 201 + 4), true);
  assert.equal(/Copy old_text exactly/.test(m), true);
});

test('not found: says when new_text is already in the file', () => {
  const m = message(() => one('const a = 2;\n', 'const a = 1;', 'const a = 2;'));
  assert.equal(/new_text is already in the file, this edit may already be applied/.test(m), true, m);
});

test('identical old and new text, and an empty old_text, are refused with the next step', () => {
  fails(() => one('abc', 'abc', 'abc'), 'nothing to change');
  const m = message(() => one('abc', '', 'x'));
  assert.equal(/use write/.test(m), true, m);
  assert.equal(/app_write/.test(message(() => applyOne('abc', { old_text: '', new_text: 'x' }, { writeTool: 'app_write' }))), true);
});

test('closestLines returns nothing for an empty probe', () => {
  assert.equal(closestLines('abc\ndef', '   \n  ').length, 0);
});

test('a batch applies in order, each to the result of the one before', () => {
  const r = applyEdits('one two\nthree\n', [
    { old_text: 'one', new_text: 'ONE' },
    { old_text: 'ONE two', new_text: 'first' },
  ], { path: 'a.txt' });
  assert.equal(r.text, 'first\nthree\n');
  assert.equal(r.results.length, 2);
});

test('a batch where the second edit fails throws, names the edit, and changes nothing it returns', () => {
  let saved = null;
  const m = message(() => { saved = applyEdits('one two\n', [{ old_text: 'one', new_text: 'ONE' }, { old_text: 'missing', new_text: 'x' }], { path: 'a.txt' }).text; });
  assert.equal(saved, null);
  assert.equal(m.startsWith('a.txt: edit 2 of 2 failed, so nothing was saved: old_text was not found.'), true, m);
});

test('one edit that fails names the path and no edit number', () => {
  const m = message(() => applyEdits('abc\n', [{ old_text: 'zzz', new_text: 'x' }], { path: 'notes/a.md' }));
  assert.equal(m.startsWith('notes/a.md: old_text was not found.'), true, m);
});
