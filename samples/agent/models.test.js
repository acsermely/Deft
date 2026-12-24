import { test, assert } from '/_barebone/v1/test.js';
import { complete, onlyFree } from './api.js';
import { outputLimit, shouldCompact } from './context.js';
import { MODELS, slim, effortFor, effortsOf, remember, forgetPick, recent, find, priceText, expiryText, isGone, replacementFor, loadCatalog, contextWindow, maxContext, contextShare, setContextShare, minShare, FREE_MODEL, DEFAULT_MODEL } from './models.js';

const raw = (id, more = {}) => ({
  id, name: `Maker: ${id}`, context_length: 1000, pricing: { prompt: '0.000001', completion: '0.000002' }, architecture: { input_modalities: ['text', 'image'] },
  supported_parameters: ['tools'], endpoints: ['/api/v1/chat/completions'], reasoning: { supported_efforts: ['max', 'high', 'low'] }, ...more,
});

test('a list entry keeps what the picker needs', () => {
  const m = slim(raw('a/one', { expiration_date: '2027-01-10' }));
  assert.equal(m.label, 'a/one');
  assert.equal(m.efforts.join(), 'low,high,max');
  assert.equal(m.vision && m.usable, true);
  assert.equal(priceText(m), 'from $1 in · $2 out per M');
  assert.equal(expiryText(m).includes('10'), true);
});

test('models without tools or streamed chat are not usable', () => {
  assert.equal(slim(raw('a/x', { supported_parameters: [] })).usable, false);
  assert.equal(slim(raw('a/x:batch', { endpoints: ['/api/v1/batches'] })).usable, false);
});

test('the effort sent is one the model takes', () => {
  remember(slim(raw('a/three')));
  remember(slim(raw('a/off', { reasoning: { supported_efforts: ['none', 'low', 'high'] } })));
  remember(slim(raw('a/plain', { reasoning: null })));
  remember(slim(raw('a/unsaid', { reasoning: { mandatory: false } })));
  assert.equal(effortFor('a/three', 'minimal'), 'low');
  assert.equal(effortFor('a/three', 'medium'), 'low');
  assert.equal(effortFor('a/three', 'max'), 'max');
  assert.equal(effortFor('a/off', 'minimal'), 'low');
  assert.equal(effortFor('a/off', 'none'), 'none');
  assert.equal(effortFor('a/plain', 'high'), undefined);
  assert.equal(effortFor('a/unsaid', 'medium'), 'medium');
  assert.equal(effortsOf('never/heard-of').length, 4);
});

test('suggested models stay out of the picks', () => {
  remember(MODELS[0]);
  assert.equal(recent.includes(MODELS[0].id), false);
  assert.equal(recent[0], 'a/unsaid');
});

test('a pick can be taken off the list and picked again', () => {
  remember({ id: 'd/gone', label: 'gone' });
  const before = recent.length;
  forgetPick('d/gone');
  forgetPick('d/never-picked');
  assert.equal(recent.includes('d/gone'), false);
  assert.equal(recent.length, before - 1);
  remember({ id: 'd/gone', label: 'gone' });
  assert.equal(recent[0], 'd/gone');
  forgetPick('d/gone');
});

test('the live list replaces the details and shows which models are gone', async () => {
  assert.equal(isGone('a/three'), false);
  const real = globalThis.fetch;
  globalThis.fetch = async () => new Response(JSON.stringify({ data: [raw(DEFAULT_MODEL), raw(FREE_MODEL), raw('a/x', { supported_parameters: [] })] }));
  try {
    assert.equal((await loadCatalog()).length, 2);
  } finally { globalThis.fetch = real; }
  assert.equal(find(DEFAULT_MODEL).contextLength, 1000);
  assert.equal(isGone(DEFAULT_MODEL), false);
  assert.equal(isGone('a/three'), true);
  assert.equal(replacementFor('a/three').id, DEFAULT_MODEL);
  assert.equal(replacementFor('b/gone:free').id, FREE_MODEL);
});

test('the context limit is a share of the maximum, kept per model', () => {
  remember({ id: 'c/big', label: 'big', contextLength: 1000000 });
  remember({ id: 'c/other', label: 'other', contextLength: 400000 });
  remember({ id: 'c/small', label: 'small', contextLength: 32000 });
  assert.equal(contextShare('c/big'), 50);
  assert.equal(contextWindow('c/big'), 500000);
  setContextShare('c/big', 75);
  assert.equal(contextWindow('c/big'), 750000);
  assert.equal(contextWindow('c/other'), 200000);
  setContextShare('c/big', 60);
  assert.equal(contextShare('c/big'), 50);
  setContextShare('c/other', 0);
  assert.equal(contextWindow('c/other'), 100000);
  assert.equal(maxContext('c/other'), 400000);
});

test('steps too small to work in are not used', () => {
  remember({ id: 'c/mid', label: 'mid', contextLength: 100000 });
  assert.equal(minShare('c/big'), 25);
  assert.equal(minShare('c/mid'), 75);
  assert.equal(contextShare('c/mid'), 75);
  setContextShare('c/mid', 25);
  assert.equal(contextWindow('c/mid'), 75000);
  assert.equal(minShare('c/small'), 100);
  assert.equal(contextWindow('c/small'), 32000);
});

test('a small model has room to work and to reply', () => {
  assert.equal(outputLimit(16384, 1000000, { measured: 0, estimated: 0 }), 16384);
  assert.equal(outputLimit(16384, 16384, { measured: 6000, estimated: 0 }), 10220);
  assert.equal(shouldCompact(6000, 16384), false);
  assert.equal(shouldCompact(14000, 16384), true);
  assert.equal(shouldCompact(300000, 500000), false);
});

test('an old list is shown at once while the new one loads', async () => {
  const real = [globalThis.fetch, Date.now];
  const later = Date.now() + 2 * 24 * 60 * 60 * 1000;
  let asked = 0;
  Date.now = () => later;
  globalThis.fetch = () => { asked++; return new Promise(() => undefined); };
  try {
    assert.equal((await loadCatalog()).length, 2);
    assert.equal(asked, 1);
  } finally { [globalThis.fetch, Date.now] = real; }
});

test('requests ask for the cheaper providers, and only Claude is asked to cache the conversation', async () => {
  const real = globalThis.fetch;
  const sent = [];
  globalThis.fetch = async (url, init) => { sent.push(JSON.parse(init.body)); return new Response('data: [DONE]\n\n'); };
  try {
    for (const model of ['~anthropic/claude-opus-latest', 'anthropic/claude-opus-5.6', DEFAULT_MODEL]) await complete({ key: 'test', model, messages: [] });
  } finally { globalThis.fetch = real; }
  assert.equal(sent.map((b) => b.cache_control?.type || 'none').join(), 'ephemeral,ephemeral,none');
  assert.equal(sent.map((b) => b.provider.sort).join(), 'price,price,price');
});

test('fast mode asks for the fastest provider, in a session of its own', async () => {
  const real = globalThis.fetch;
  const sent = [];
  globalThis.fetch = async (url, init) => { sent.push([JSON.parse(init.body), init.headers['x-session-id']]); return new Response('data: [DONE]\n\n'); };
  try {
    for (const fast of [false, true]) await complete({ key: 'test', model: DEFAULT_MODEL, messages: [], sessionId: 'chat', fast });
  } finally { globalThis.fetch = real; }
  assert.equal(sent.map(([b, header]) => `${b.provider.sort} ${b.session_id} ${header}`).join(), 'price chat chat,throughput chat-fast chat-fast');
});

test('an account without credit is told apart, and a silent answer counts as credit', async () => {
  const real = globalThis.fetch;
  const answers = [new Response('{"data":{"is_free_tier":true}}'), new Response('{"data":{"is_free_tier":false}}'), new Response('', { status: 500 })];
  globalThis.fetch = async () => answers.shift();
  try {
    assert.equal([await onlyFree('k'), await onlyFree('k'), await onlyFree('k')].join(), 'true,false,false');
  } finally { globalThis.fetch = real; }
});
