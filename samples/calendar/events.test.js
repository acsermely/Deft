// Calendar data tests: which days an event is on.
import { test, assert } from '/_barebone/v1/test.js';
import { normalise, onDay, toUtcDate } from './events.js';

const at = (d, h = 0) => new Date(2027, 2, d, h).getTime();
const titles = (events, d) => onDay(events.map(normalise), new Date(2027, 2, d)).map((e) => e.title);

test('an event over several days is on each of them', () => {
  const trip = [{ title: 'Trip', dtStart: at(3, 18), dtEnd: at(5, 10), allDay: false }];
  assert.equal([2, 3, 4, 5, 6].map((d) => titles(trip, d).length), [0, 1, 1, 1, 0]);
});
test('an event that ends at midnight stays on its day', () => {
  assert.equal(titles([{ title: 'Party', dtStart: at(3, 20), dtEnd: at(4), allDay: false }], 4), []);
});
test('an all-day event is on its own dates in any time zone', () => {
  const day = [{ title: 'Holiday', dtStart: Date.UTC(2027, 2, 3), dtEnd: Date.UTC(2027, 2, 4), allDay: true }];
  assert.equal([2, 3, 4].map((d) => titles(day, d).length), [0, 1, 0]);
  assert.equal(toUtcDate(at(3, 15)), Date.UTC(2027, 2, 3));
});
test('all-day events come first', () => {
  assert.equal(titles([{ title: 'Call', dtStart: at(3, 1), dtEnd: at(3, 2), allDay: false }, { title: 'Holiday', dtStart: Date.UTC(2027, 2, 3), dtEnd: Date.UTC(2027, 2, 4), allDay: true }], 3), ['Holiday', 'Call']);
});
