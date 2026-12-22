import { test, assert } from '/_barebone/v1/test.js';
import { complete } from './api.js';

const event = (delta) => `data: ${JSON.stringify({ choices: [{ delta }] })}\n\n`;

/** Answers the next request with these pieces; `more` (or an Error) says what comes after them. */
async function ask(pieces, { more = null, signal } = {}) {
  const real = globalThis.fetch;
  let cancelled = false;
  let i = 0;
  globalThis.fetch = async () => new Response(new ReadableStream({
    pull(c) {
      if (i < pieces.length) c.enqueue(new TextEncoder().encode(pieces[i++]));
      else if (more instanceof Error) c.error(more);
      else if (more) c.enqueue(new TextEncoder().encode(more));
      else c.close();
    },
    cancel() { cancelled = true; },
  }));
  try { return { r: await complete({ key: 'k', model: 'm', messages: [], signal }), cancelled }; } catch (e) { return { e, cancelled }; } finally { globalThis.fetch = real; }
}

test('a model that thinks the same line for ever is cut off, and the request with it', async () => {
  const { e, cancelled } = await ask([], { more: event({ reasoning: 'Wait, let me check line 90 again.\n' }) });
  assert.equal(e.kind, 'loop');
  assert.equal(cancelled, true);
});

test('a connection that drops in the middle can be asked again', async () => {
  const { e } = await ask([event({ content: 'Hel' })], { more: new Error('gone') });
  assert.equal(e.kind, 'network');
  assert.equal(e.partial, true);
});

test('Stop is never taken for a finished answer', async () => {
  const ctrl = new AbortController();
  ctrl.abort();
  const { e } = await ask([event({ content: 'half' })], { signal: ctrl.signal });
  assert.equal(e.kind, 'aborted');
});

test('a whole answer comes through', async () => {
  const { r } = await ask([event({ reasoning: 'Hm.' }), event({ content: 'Hel' }), event({ content: 'lo' }), 'data: [DONE]\n\n']);
  assert.equal(r.content, 'Hello');
  assert.equal(r.reasoning, 'Hm.');
});
