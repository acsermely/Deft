import { test, assert } from '/_barebone/v1/test.js';
import { LoopGuard } from './loop.js';

const caught = (text, thinking = true) => {
  const g = new LoopGuard(thinking);
  for (let i = 0; i < text.length; i += 17) if (g.add(text.slice(i, i + 17))) return i;
  return -1;
};
const prose = Array.from({ length: 200 }, (_, i) => `Point ${i}: ${['read', 'check', 'fix', 'test'][i % 4]} the ${['list', 'radar', 'sheet', 'store', 'canvas'][i % 5]} in file ${String.fromCharCode(97 + (i % 26))}${i * 7}.js, ${'x'.repeat(i % 13)} then go on.`).join('\n');

test('one line over and over is caught early', () => {
  const at = caught(`${prose}\n${'Wait, let me check line 90 again.\n'.repeat(200)}`);
  assert.equal(at > prose.length && at < prose.length + 1500, true);
  assert.equal(caught('no no '.repeat(400), false) > 0, true);
});

test('a longer passage over and over is caught', () => {
  assert.equal(caught(`${prose}\n${prose.slice(0, 900).repeat(6)}`) > 0, true);
});

test('lines that only count up are caught in thinking, not in an answer', () => {
  const list = Array.from({ length: 60 }, (_, i) => `Step ${i}: look at line ${i * 3} once more.`).join('\n');
  assert.equal(caught(list) > 0, true);
  assert.equal(caught(list, false), -1);
});

test('normal text, code and a passage said twice are left alone', () => {
  assert.equal(caught(prose), -1);
  assert.equal(caught(prose.slice(0, 1500).repeat(2)), -1);
  assert.equal(caught(`| a | b |\n|${'-'.repeat(200)}|\n${prose}`), -1);
});

test('data a game is planned with is not a loop', () => {
  const n = (i) => (i * 7919) % 600;
  const rows = (make, count) => `Level:\n${Array.from({ length: count }, (_, i) => make(i)).join('\n')}\n`;
  const row = `#${'.'.repeat(30)}#`;
  for (const thinking of [true, false]) {
    assert.equal(caught(rows((i) => `  { x: ${n(i)}, y: ${n(i + 1)} },`, 100), thinking), -1);
    assert.equal(caught(rows((i) => `  [${n(i)}, ${n(i + 1)}, ${n(i + 2)}],`, 100), thinking), -1);
    assert.equal(caught(rows(() => row, 64), thinking), -1);
    assert.equal(caught(rows(() => `[${'0, '.repeat(31)}0],`, 32), thinking), -1);
  }
  assert.equal(caught(rows(() => row, 400)) > 0, true);
});
