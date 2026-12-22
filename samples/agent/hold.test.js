import { test, assert } from '/_barebone/v1/test.js';
import { whyHold, readWeb, WEB, PERMISSION, UNKNOWN } from './hold.js';

const manifest = (...ids) => JSON.stringify({ capabilities: ids.map((id) => ({ id, reason: 'x' })) });

test('a clean change goes live by itself', () => {
  assert.equal(whyHold(manifest('contacts'), manifest('contacts'), false), '');
  assert.equal(whyHold(manifest('contacts', 'sms'), manifest('contacts'), false), '');
  assert.equal(whyHold('{}', '{}', true), '');
});

test('a new permission waits, also when another one goes', () => {
  assert.equal(whyHold(manifest('sms'), manifest('contacts'), false), PERMISSION);
  assert.equal(whyHold('{}', manifest('contacts'), false), PERMISSION);
});

test('after a web page, changes to an app with permissions wait', () => {
  assert.equal(whyHold(manifest('contacts'), manifest('contacts'), true), WEB);
  assert.equal(whyHold(manifest('contacts'), '{}', true), WEB);
});

test('the web page is named beside every other reason', () => {
  assert.equal(whyHold('{}', manifest('contacts'), true), `${PERMISSION} ${WEB}`);
  assert.equal(whyHold('{}', '{}', true, 'The checks found errors.'), `The checks found errors. ${WEB}`);
  assert.equal(whyHold('{}', manifest('sms'), true, 'It failed.'), `It failed. ${PERMISSION} ${WEB}`);
  assert.equal(whyHold('{', manifest(), true), `${UNKNOWN} ${WEB}`);
  assert.equal(whyHold('{', manifest(), false, 'It failed.'), 'It failed.');
});

test('a manifest that cannot be read waits', () => {
  assert.equal(whyHold(undefined, manifest(), false), UNKNOWN);
  assert.equal(whyHold('{', manifest(), false), UNKNOWN);
});

test('a chat counts as having read the web after a page opened, also once it was compacted away', () => {
  assert.equal(readWeb({ messages: [{ role: 'tool', _name: 'web_fetch', _status: 'denied' }] }), false);
  assert.equal(readWeb({ messages: [{ role: 'tool', _name: 'web_fetch', _status: 'ok' }] }), true);
  assert.equal(readWeb({ messages: [], webRead: true }), true);
});
