import { test, assert } from '/_barebone/v1/test.js';
import { MAX_RUNS, begin, end, abort, moveTo, runOf, busyIn, statusIn, askingIn, whyNot, errorOf, setError } from './runs.js';
import { serial } from './queue.js';

const chat = (id, workspace = 'home') => ({ id, workspace });

test('chats run side by side up to the limit', () => {
  const rs = Array.from({ length: MAX_RUNS }, (_, i) => begin(chat(`a${i}`)));
  assert.equal(!!whyNot(chat('more')), true);
  end(rs[0]);
  assert.equal(whyNot(chat('more')), '');
  rs.slice(1).forEach(end);
  assert.equal(!!busyIn('home'), false);
});

test('two chats never change the same app at once', () => {
  const r = begin(chat('one', 'game'));
  assert.equal(!!whyNot(chat('two', 'game')), true);
  assert.equal(whyNot(chat('two', 'synth')), '');
  end(r);
  assert.equal(whyNot(chat('two', 'game')), '');
});

test('a run that moves to the new app frees the chat it came from', () => {
  const home = chat('home1');
  const app = chat('app1', 'radar');
  const r = begin(home);
  moveTo(r, app);
  assert.equal(runOf(home), null);
  assert.equal(runOf(app), r);
  assert.equal(whyNot(home), '');
  assert.equal(statusIn('radar'), 'busy');
  end(r);
});

test('stopping declines only the cards of that chat', () => {
  const said = [];
  const a = begin(chat('a'));
  const b = begin(chat('b'));
  a.cards.push({ kind: 'write', resolve: (v) => said.push(v) });
  b.cards.push({ kind: 'ask', resolve: () => said.push('b') });
  assert.equal(statusIn('home'), 'ask');
  assert.equal(askingIn('home').id, 'a');
  abort(a);
  assert.equal(said.join(), 'false');
  assert.equal(!!b.ctrl.signal.aborted, false);
  assert.equal(b.cards.length, 1);
  end(a); end(b);
});

test('an error belongs to its chat until the next run', () => {
  const c = chat('e');
  setError(c, { kind: 'rate', message: 'x' });
  assert.equal(errorOf(chat('other')), null);
  assert.equal(errorOf(c).kind, 'rate');
  end(begin(c));
  assert.equal(errorOf(c), null);
});

test('queued jobs run one after the other, and a stopped one lets go without running', async () => {
  const run = serial();
  const log = [];
  let open;
  const first = run(() => new Promise((r) => { log.push('1'); open = r; }));
  const ctrl = new AbortController();
  const second = run(() => { log.push('2'); }, ctrl.signal).catch((e) => e.message);
  const third = run(() => { log.push('3'); });
  ctrl.abort();
  assert.equal(await second, 'Stopped');
  assert.equal(log.join(), '1');
  open();
  await first; await third;
  assert.equal(log.join(), '1,3');
});
