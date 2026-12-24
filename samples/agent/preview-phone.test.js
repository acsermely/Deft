// The pure parts of Preview's sample phone (preview-phone.js): the frame's questions, the real Bluetooth allowlist, the caption and
// the outcome dialogs in order. The real Bluetooth session is in preview-phone-real.test.js.
import { test, assert } from '/_barebone/v1/test.js';
import { answerFrame, checkChoose, checkReal, choiceQueue, previewCaption, realPrefixes, REAL_METHODS } from './preview-phone.js';

test('choose: a question with a title, detail and options comes through checked', () => {
  const c = checkChoose({ type: 'choose', id: 'q1', title: 'Pay $4.99', detail: 'Monthly plan', options: [{ id: 'ok', label: 'Payment succeeded' }, { id: 'no', label: 'Payment failed' }, { id: 'x', label: 'Cancel' }] });
  assert.equal(c.id, 'q1');
  assert.equal(c.title, 'Pay $4.99');
  assert.equal(c.detail, 'Monthly plan');
  assert.equal(c.options.map((o) => o.id), ['ok', 'no', 'x']);
});

test('choose: the title is cut to 100 characters and the detail to 500, and both are text', () => {
  const c = checkChoose({ type: 'choose', id: 'q', title: 'T'.repeat(300), detail: '<b>x</b>'.repeat(200), options: [{ id: 'a', label: 'A' }] });
  assert.equal(c.title.length, 100);
  assert.equal(c.detail.length, 500);
  assert.equal(c.detail.startsWith('<b>x</b>'), true);
});

test('choose: malformed options are dropped, duplicates too, and no options means no question', () => {
  const c = checkChoose({ type: 'choose', id: 'q', title: 'Send?', options: [null, 'ok', { id: '', label: 'A' }, { id: 'b', label: '' }, { id: 'c', label: 'C' }, { id: 'c', label: 'again' }, { id: 7, label: 'num' }] });
  assert.equal(c.options, [{ id: 'c', label: 'C' }]);
  assert.equal(checkChoose({ type: 'choose', id: 'q', title: 'Send?', options: [] }), null);
  assert.equal(checkChoose({ type: 'choose', id: 'q', title: 'Send?', options: 'ok' }), null);
});

test('choose: more than four options keep the first three and the last, which is the cancel-like one', () => {
  const options = ['a', 'b', 'c', 'd', 'e', 'cancel'].map((id) => ({ id, label: id }));
  const c = checkChoose({ type: 'choose', id: 'q', title: 'Pick', options });
  assert.equal(c.options.map((o) => o.id), ['a', 'b', 'c', 'cancel']);
});

test('choose: an empty title, a bad id or another type is refused', () => {
  assert.equal(checkChoose({ type: 'choose', id: 'q', title: '   ', options: [{ id: 'a', label: 'A' }] }), null);
  assert.equal(checkChoose({ type: 'choose', id: 3, title: 'T', options: [{ id: 'a', label: 'A' }] }), null);
  assert.equal(checkChoose({ type: 'choose', id: 'q'.repeat(65), title: 'T', options: [{ id: 'a', label: 'A' }] }), null);
  assert.equal(checkChoose({ type: 'real', id: 'q', title: 'T', options: [{ id: 'a', label: 'A' }] }), null);
  assert.equal(checkChoose(null), null);
});

test('real: only the listed Bluetooth methods get through', () => {
  for (const method of REAL_METHODS) assert.equal(checkReal({ type: 'real', id: 'r', method, args: {} }).method, method);
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'ble.pair', args: {} }), null);
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'ble.central', args: {} }), null);
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'files.read', args: { path: '/x' } }), null);
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'constructor', args: {} }), null);
});

test('real: the arguments must be an object; none means none', () => {
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'ble.connect' }).args, {});
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'ble.connect', args: ['x'] }), null);
  assert.equal(checkReal({ type: 'real', id: 'r', method: 'ble.connect', args: 'x' }), null);
  assert.equal(checkReal({ type: 'real', id: '', method: 'ble.state', args: {} }), null);
});

test('real: answered only in a Preview; a check gets nothing, and what may not run for real is refused', async () => {
  const choose = async () => 'ok';
  const phone = { answer: async () => ({ ok: true, value: 1 }) };
  const q = { type: 'choose', id: 'q', title: 'Pay?', options: [{ id: 'ok', label: 'Yes' }] };
  assert.equal(await answerFrame(q, { preview: false, choose, phone }), null);
  assert.equal(await answerFrame({ type: 'real', id: 'r', method: 'ble.state', args: {} }, { preview: false, choose, phone }), null);
  const refused = async (method, to) => (await answerFrame({ type: 'real', id: 'r', method, args: {} }, { preview: true, choose, phone: to }))?.error?.code;
  assert.equal(await refused('ble.state', null), 'unavailable');
  assert.equal(await refused('android.sms.send', phone), 'unavailable');
  assert.equal(await answerFrame({ type: 'real', id: 'r', method: 'ble.state', args: {} }, { preview: true, choose, phone }), { type: 'real-result', id: 'r', ok: true, value: 1 });
});

test('choose: the answer is the picked option, and closing it sends nothing', async () => {
  const q = { type: 'choose', id: 'q', title: 'Pay?', options: [{ id: 'ok', label: 'Yes' }, { id: 'no', label: 'No' }] };
  assert.equal(await answerFrame(q, { preview: true, choose: async () => 'no' }), { type: 'chosen', id: 'q', option: 'no' });
  assert.equal(await answerFrame(q, { preview: true, choose: async () => null }), null);
  assert.equal(await answerFrame(q, { preview: true, choose: null }), null);
});

test('caption: nothing when the app declares no capability; the Bluetooth part follows what is real', () => {
  assert.equal(previewCaption({ capabilities: false, bluetooth: false, real: false }), '');
  assert.equal(previewCaption({ capabilities: true, bluetooth: false, real: false }), 'Sample data: nothing is really sent, called or paid.');
  assert.equal(previewCaption({ capabilities: true, bluetooth: true, real: false }), 'Sample data: nothing is really sent, called or paid. Bluetooth devices are samples.');
  assert.equal(previewCaption({ capabilities: true, bluetooth: true, real: true }), 'Sample data: nothing is really sent, called or paid. Bluetooth is real.');
});

test('real prefixes: only with a declared ble.central, a bridge that has ble.state, and a granted or askable Agent grant', () => {
  const all = { declaresBle: true, bridge: true, supportsBleState: true, agentState: 'granted' };
  assert.equal(realPrefixes(all), ['ble.']);
  assert.equal(realPrefixes({ ...all, agentState: 'prompt' }), ['ble.']);
  assert.equal(realPrefixes({ ...all, agentState: 'undeclared' }), []);
  assert.equal(realPrefixes({ ...all, agentState: 'denied' }), []);
  assert.equal(realPrefixes({ ...all, agentState: undefined }), []);
  assert.equal(realPrefixes({ ...all, declaresBle: false }), []);
  assert.equal(realPrefixes({ ...all, bridge: false }), []);
  assert.equal(realPrefixes({ ...all, supportsBleState: false }), []);
});

test('queue: one outcome dialog at a time, in the order asked', async () => {
  const shown = [];
  let answerOf = null;
  const q = choiceQueue((c, answer) => { shown.push(c.id); answerOf = answer; });
  const a = q.ask({ id: 'a' });
  const b = q.ask({ id: 'b' });
  assert.equal(shown, ['a']);
  answerOf('ok');
  assert.equal(await a, 'ok');
  assert.equal(shown, ['a', 'b']);
  answerOf('no');
  assert.equal(await b, 'no');
});

test('queue: a second answer to the same dialog is ignored', async () => {
  let answerOf = null;
  const shown = [];
  const q = choiceQueue((c, answer) => { shown.push(c.id); answerOf = answer; });
  const a = q.ask({ id: 'a' });
  const b = q.ask({ id: 'b' });
  const first = answerOf;
  first('ok');
  first('late'); // the dialog of a is gone: this does not answer b
  assert.equal(await a, 'ok');
  assert.equal(shown, ['a', 'b']);
  answerOf('no');
  assert.equal(await b, 'no');
});

test('queue: closing the Preview drops the open and the waiting questions, and later ones', async () => {
  let answerOf = null;
  const shown = [];
  const q = choiceQueue((c, answer) => { shown.push(c.id); answerOf = answer; });
  const a = q.ask({ id: 'a' });
  const b = q.ask({ id: 'b' });
  q.close();
  assert.equal(await a, null);
  assert.equal(await b, null);
  assert.equal(await q.ask({ id: 'c' }), null);
  assert.equal(shown, ['a']);
  answerOf('ok');
  assert.equal(shown, ['a']);
});
