import { test, assert } from '/_barebone/v1/test.js';
import { setHeld, heldFor, markWeb, fromWeb, forgetBefore, record } from './undo.js';

const dev = async () => ({ data: 'x' });

test('why an app waits is kept per app until its changes are discarded or go live', async () => {
  await setHeld('one', 'It needs a new permission.');
  await markWeb('one');
  assert.equal(await heldFor('one'), 'It needs a new permission.');
  assert.equal(await heldFor('two'), '');
  await forgetBefore('one');
  assert.equal(await heldFor('one'), '');
  assert.equal(await fromWeb('one'), false);
  await setHeld('one', 'The checks found errors.');
  await record(dev, 'one', [{ path: 'a.js' }]);
  assert.equal(await heldFor('one'), '');
});
