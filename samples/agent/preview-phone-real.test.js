// The real Bluetooth side of a Preview (realPhone in preview-phone.js): answers, forwarded events, and the clean-up on close.
import { test, assert } from '/_barebone/v1/test.js';
import { realPhone } from './preview-phone.js';

const tick = () => new Promise((resolve) => setTimeout(resolve, 0));

// A bridge that records its calls. `pending` answers the connect (or any call) later, when the test says so.
function fakeBridge({ failConnect = false } = {}) {
  const calls = [];
  const subs = new Map();
  const unsubs = [];
  const call = async (method, args) => {
    calls.push([method, args]);
    if (method === 'ble.connect' && failConnect) throw Object.assign(new Error('no such device'), { code: 'unavailable', name: 'UnavailableError' });
    if (method === 'ble.state') return { available: true, enabled: true };
    return null;
  };
  const on = (name, fn) => {
    subs.set(name, fn);
    return () => { unsubs.push(name); subs.delete(name); };
  };
  return { calls, subs, unsubs, call, on };
}

test('real phone: answers the calls, and forwards the ble events while it is open', async () => {
  const b = fakeBridge();
  const sent = [];
  const phone = realPhone({ send: b.call, on: b.on, forward: (m) => sent.push(m) });
  assert.equal(await phone.answer({ id: 'r1', method: 'ble.state', args: {} }), { ok: true, value: { available: true, enabled: true } });
  b.subs.get('ble.scanResult')({ address: 'AA' });
  assert.equal(sent, [{ type: 'real-event', name: 'ble.scanResult', payload: { address: 'AA' } }]);
  phone.close();
});

test('real phone: a failed call is an error with its code, name and message, never a throw', async () => {
  const b = fakeBridge({ failConnect: true });
  const phone = realPhone({ send: b.call, on: b.on, forward: () => {} });
  const reply = await phone.answer({ id: 'r2', method: 'ble.connect', args: { deviceId: 'AA' } });
  assert.equal(reply, { ok: false, error: { code: 'unavailable', name: 'UnavailableError', message: 'no such device' } });
  phone.close();
});

test('real phone: close unsubscribes, stops the scan, and disconnects every device it connected', async () => {
  const b = fakeBridge();
  const phone = realPhone({ send: b.call, on: b.on, forward: () => {} });
  await phone.answer({ id: 'c1', method: 'ble.connect', args: { deviceId: 'AA' } });
  await phone.answer({ id: 'c2', method: 'ble.connect', args: { deviceId: 'BB' } });
  await phone.answer({ id: 'c3', method: 'ble.disconnect', args: { deviceId: 'BB' } });
  phone.close();
  await tick();
  assert.equal(b.unsubs.length, 5);
  assert.equal(b.subs.size, 0);
  const after = b.calls.slice(3).map(([m, a]) => [m, a]);
  assert.equal(after.some(([m]) => m === 'ble.scanStop'), true);
  assert.equal(after.filter(([m]) => m === 'ble.disconnect').map(([, a]) => a.deviceId), ['AA']);
  phone.close();
  await tick();
  assert.equal(b.calls.filter(([m]) => m === 'ble.scanStop').length, 1);
});

test('real phone: close still runs when the bridge refuses the clean-up calls', async () => {
  const b = fakeBridge();
  const refusing = async (method, args) => { b.calls.push([method, args]); throw new Error('gone'); };
  const phone = realPhone({ send: refusing, on: b.on, forward: () => {} });
  phone.close();
  await tick();
  assert.equal(b.subs.size, 0);
});

test('real phone: after close nothing is forwarded, and a late answer goes nowhere', async () => {
  let release;
  const b = fakeBridge();
  const slow = (method, args) => new Promise((resolve) => { release = () => resolve({ ok: 1 }); b.calls.push([method, args]); });
  const sent = [];
  const phone = realPhone({ send: slow, on: b.on, forward: (m) => sent.push(m) });
  const pending = phone.answer({ id: 'late', method: 'ble.read', args: { deviceId: 'AA', service: 's', characteristic: 'c' } });
  phone.close();
  release();
  assert.equal(await pending, null);
  b.subs.get('ble.scanResult')?.({ address: 'x' });
  assert.equal(sent, []);
  assert.equal(await phone.answer({ id: 'after', method: 'ble.state', args: {} }), null);
});

test('real phone: a connect that finishes after close is disconnected at once', async () => {
  let release;
  const calls = [];
  const call = (method, args) => new Promise((resolve) => { calls.push([method, args]); if (method === 'ble.connect') release = () => resolve(null); else resolve(null); });
  const phone = realPhone({ send: call, on: () => () => {}, forward: () => {} });
  const pending = phone.answer({ id: 'k', method: 'ble.connect', args: { deviceId: 'ZZ' } });
  phone.close();
  release();
  assert.equal(await pending, null);
  await tick();
  assert.equal(calls.filter(([m]) => m === 'ble.disconnect').map(([, a]) => a.deviceId), ['ZZ']);
});
