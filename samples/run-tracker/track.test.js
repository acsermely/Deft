// Run Tracker maths tests: distance, noise, jumps and long runs.
import { test, assert } from '/_barebone/v1/test.js';
import { newRun, addFix, thin, timeText, paceText, layout } from './track.js';

// One step north of about 11 metres every 4 seconds.
const fix = (i, more) => ({ lat: 47.5 + i * 0.0001, lng: 19, accuracy: 8, time: i * 4000, ...more });
const runOf = (n) => { let run = newRun(0); for (let i = 0; i < n; i++) run = addFix(run, fix(i)); return run; };

test('distance adds up', () => assert(Math.abs(runOf(91).metres - 1000) < 5));
test('standing still adds nothing', () => {
  const run = runOf(2);
  assert.equal(addFix(run, fix(1, { lat: 47.50012, time: 60000 })), run);
});
test('a vague fix and a GPS jump are ignored', () => {
  const run = runOf(2);
  assert.equal(addFix(run, fix(9, { accuracy: 80 })), run);
  assert.equal(addFix(run, { lat: 47.6, lng: 19, accuracy: 5, time: 8000 }), run);
});
test('a very long run keeps its distance and its start', () => {
  const run = runOf(2500);
  assert(run.points.length <= 2000);
  assert.equal(run.points[0][0], 47.5);
  assert(Math.abs(run.metres - 2499 * 11.12) < 60);
});
test('thinning keeps both ends', () => assert.equal(thin([1, 2, 3, 4, 5], 3), [1, 3, 5]));
test('time and pace', () => {
  assert.equal([timeText(65000), timeText(3725000)], ['1:05', '1:02:05']);
  assert.equal([paceText(10, 60000), paceText(2000, 600000)], ['–', '5:00']);
});
test('the route fits its box', () => {
  const at = layout(runOf(200).points).line.split(/[ ,]/).map(Number);
  assert(at.every((n) => n >= 0 && n <= 300));
  assert.equal(layout([]), null);
});
