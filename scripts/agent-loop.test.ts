// The Agent's loop (samples/agent/harness.js, api.js, compaction.js, context.js, prompt.js, models.js) run against a
// scripted fetch: OpenRouter's model list and endpoint lists by URL, chat replies as SSE bodies. The tool modules touch
// the launcher bridge, so they are mocked. Run with `bun test ./scripts/agent-loop.test.ts`; it stays out of samples/
// (scripts/app-tests.ts runs the on-device tests there).
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { mock, test, expect, spyOn } from 'bun:test';

const AGENT = resolve(import.meta.dir, '../samples/agent');
// The cache-busting suffix the Agent's modules import each other with; read, not copied, so a bump changes nothing here.
const V = readFileSync(resolve(AGENT, 'harness.js'), 'utf8').match(/from '\.\/api\.js\?v=(\d+)'/)?.[1];
if (!V) throw new Error('harness.js: no ?v= suffix found');
const mod = (name: string) => `${AGENT}/${name}.js?v=${V}`;

const TOOL_DEFS = [
  { name: 'docs_read', description: 'Read a doc', parameters: { type: 'object', properties: {} } },
  { name: 'app_write', description: 'Write a file', parameters: { type: 'object', properties: {} }, kind: 'stage' },
  { name: 'app_verify', description: 'Check the app', parameters: { type: 'object', properties: {} } },
  { name: 'build_app', description: 'Start a new app', parameters: { type: 'object', properties: {} }, kind: 'build' },
  { name: 'app_look', description: 'Look at the app', parameters: { type: 'object', properties: {} }, kind: 'read' },
];
// A picture as app_look returns it (a data URL, JPEG); the tests check where it goes and that nothing else keeps it.
const SHOT = 'data:image/jpeg;base64,U0hPVF9BX1BJQ1RVUkU=';
const DOC = 'docs '.repeat(6000); // 30000 characters: the doc the tests check whole
const SHORT = (path: string) => `${path} ${'d'.repeat(2000)}`;

mock.module(mod('fs-tools'), () => ({
  EXEC: { read: async () => '' },
  preview: async () => '',
  clip: (s: string, n = 14000) => (s.length > n ? `${s.slice(0, n)}\n[cut: ${s.length - n} more characters]` : s),
  openFiles: async () => undefined,
}));
mock.module(mod('develop-tools'), () => ({
  DEV_TOOLS: TOOL_DEFS,
  DEV_EXEC: {
    docs_read: async (a: { path: string }) => (a.path === 'rules.md' ? DOC : SHORT(a.path)),
    app_write: async () => 'Wrote app.js',
    app_verify: async () => 'PASS',
    app_look: async () => ({ text: 'Screen 360x780.\nControls and headings (0 visible).', shot: SHOT, shotWhy: '' }),
  },
}));
mock.module(mod('develop'), () => ({ explain: (e: Error) => e?.message || String(e), markWeb: async () => undefined }));
mock.module(mod('new-app'), () => ({ createApp: async () => ({ slug: 'game', name: 'Game' }) }));

const { runTurn, compact: harnessCompact } = await import(mod('harness'));
const { complete } = await import(mod('api'));
const X = await import(mod('context'));
const { apiMessages, systemPrompt } = await import(mod('prompt'));
const M = await import(mod('models'));
const { compact, promptTokens, toolDefs } = await import(mod('compaction'));
const { DEFAULT_MODEL, lowestEffort, replyLimit, refreshModels, limitBudget, limitFromEndpoints } = M;
void harnessCompact;

const frame = (choice: unknown) => `data: ${JSON.stringify({ choices: [choice] })}\n\n`;

/** One streamed reply: its thinking, its text, its tool calls, and how it finished. */
function reply({ content = '', reasoning = '', details = [], calls = [], finish = 'stop' }: { content?: string; reasoning?: string; details?: unknown[]; calls?: { id: string; name: string; args: string }[]; finish?: string } = {}) {
  const out: string[] = [];
  if (reasoning) out.push(frame({ delta: { reasoning } }));
  for (const d of details) out.push(frame({ delta: { reasoning_details: [d] } }));
  if (content) out.push(frame({ delta: { content } }));
  calls.forEach((c, i) => out.push(frame({ delta: { tool_calls: [{ index: i, id: c.id, function: { name: c.name, arguments: c.args } }] } })));
  out.push(frame({ delta: {}, finish_reason: finish }));
  out.push('data: [DONE]\n\n');
  return out.join('');
}

type Route = { match: (url: string) => boolean; respond: (url: string, init: RequestInit) => Promise<Response> | Response };
type Refusal = { status: number; message: string; headers?: Record<string, string> };

/**
 * Runs `fn` with fetch answering: chat completions from `script` in order (an SSE body, or a Refusal), the URLs in
 * `routes` by their handler, and everything else fails as offline. Returns the chat request bodies, with every URL asked
 * for in `.urls`. Past the script a chat answers "Done.".
 */
async function withFetch(script: (string | Refusal)[], fn: () => Promise<void>, routes: Route[] = []) {
  const real = globalThis.fetch;
  const requests: any[] & { urls?: string[] } = [];
  requests.urls = [];
  const queue = [...script];
  globalThis.fetch = (async (url: string | URL | Request, init?: RequestInit) => {
    const u = String(url);
    requests.urls!.push(u);
    const route = routes.find((r) => r.match(u));
    if (route) return route.respond(u, init ?? {});
    if (!u.includes('/chat/completions')) throw new Error('offline');
    requests.push(JSON.parse(String(init?.body)));
    const next = queue.shift() ?? reply({ content: 'Done.' });
    if (typeof next === 'object') {
      return new Response(JSON.stringify({ error: { message: next.message } }), { status: next.status, headers: { 'content-type': 'application/json', ...(next.headers || {}) } });
    }
    return new Response(next, { status: 200, headers: { 'content-type': 'text/event-stream' } });
  }) as typeof fetch;
  try { await fn(); } finally { globalThis.fetch = real; }
  return requests;
}

const env = () => ({
  key: 'k',
  signal: new AbortController().signal,
  askFirst: () => false,
  attention() {},
  approve: async () => true,
  approveSite: async () => 'once',
  ask: async () => null,
  update() {},
  compacting() {},
  outcome: { files: { before: async () => null } } as any,
});

/** An app chat, the way the Agent keeps it: the model is the default one, effort high. */
const appChat = (text = 'Make the game'): any => ({ id: 'chat-1', model: DEFAULT_MODEL, effort: 'high', workspace: 'my-app', fast: false, messages: [{ role: 'user', content: text }] });

const toolMsgs = (chat: any, id: string) => chat.messages.filter((m: any) => m.role === 'tool' && m.tool_call_id === id);

const endpointsFor = (...eps: object[]) => ({ data: { endpoints: eps } });
const ep = (max: number | null, extra: object = {}) => ({ max_completion_tokens: max, context_length: 131072, supported_parameters: ['tools', 'max_tokens'], ...extra });
const endpointRoute = (slug: string, body: unknown, status = 200): Route => ({
  match: (u) => u.endsWith(`/models/${slug}/endpoints`),
  respond: () => new Response(JSON.stringify(body), { status }),
});

// ---- replyLimit: OpenRouter's endpoint data ---------------------------------------------------------------------------

test('the limit is the highest value at least half of the tool-capable providers allow', () => {
  // Three of four take 65536 or more; the k-th largest with k = half rounded up.
  expect(limitFromEndpoints([ep(131072), ep(65536), ep(8192), ep(4096)])).toBe(65536);
  expect(limitFromEndpoints([ep(131072), ep(65536), ep(8192)])).toBe(65536);
  expect(limitFromEndpoints([ep(943718)])).toBe(943718);
});

test('providers without tools are ignored, and a null maximum means the context length', () => {
  expect(limitFromEndpoints([ep(999999, { supported_parameters: ['max_tokens'] }), ep(16384), ep(null, { context_length: 32768 })])).toBe(32768);
  expect(limitFromEndpoints([ep(null, { context_length: 65536 })])).toBe(65536);
});

test('empty or unusable endpoint data gives no value', () => {
  expect(limitFromEndpoints([])).toBe(0);
  expect(limitFromEndpoints(undefined)).toBe(0);
  expect(limitFromEndpoints([ep(8192, { supported_parameters: [] })])).toBe(0);
});

test('an alias is asked by its target, and the catalog top_provider 4096 is ignored', async () => {
  // The alias is in the catalog with its target; top_provider says one provider's 4096, the endpoints say 131072.
  const catalog = { data: [{ id: '~acme/fast-latest', name: 'Acme: Fast', context_length: 1048576, alias_target: { slug: 'acme/fast' }, top_provider: { max_completion_tokens: 4096 }, pricing: {}, supported_parameters: ['tools'] }] };
  await withFetch([], async () => {
    globalThis.fetch = (async () => new Response(JSON.stringify(catalog))) as typeof fetch;
    await refreshModels();
  });
  const routes = [endpointRoute('acme/fast', endpointsFor(ep(131072), ep(131072), ep(4096)))];
  const urls = await withFetch([], async () => {
    expect(await replyLimit('~acme/fast-latest')).toBe(131072);
  }, routes);
  expect(urls.urls!.some((u) => u.endsWith('/models/acme/fast/endpoints'))).toBe(true);
  expect(urls.urls!.some((u) => u.includes('~acme'))).toBe(false);
});

test('a small model with 8192 gets 8192', async () => {
  await withFetch([], async () => {
    expect(await replyLimit('lim/small')).toBe(8192);
  }, [endpointRoute('lim/small', endpointsFor(ep(8192), ep(8192)))]);
});

test('empty endpoint data falls back: the catalog limit for a model that is not an alias, else 32000', async () => {
  await withFetch([], async () => {
    expect(await replyLimit('lim/nothing')).toBe(32000);
  }, [endpointRoute('lim/nothing', endpointsFor())]);
});

test('the limit is cached for a day, and a stale value is kept when a refresh fails', async () => {
  const routes = [endpointRoute('lim/cached', endpointsFor(ep(40000), ep(60000)))];
  const first = await withFetch([], async () => {
    expect(await replyLimit('lim/cached')).toBe(60000);
    expect(await replyLimit('lim/cached')).toBe(60000);
  }, routes);
  expect(first.urls!.filter((u) => u.includes('lim/cached')).length).toBe(1);
  const real = Date.now();
  const clock = spyOn(Date, 'now').mockImplementation(() => real + 25 * 60 * 60 * 1000);
  try {
    const later = await withFetch([], async () => {
      expect(await replyLimit('lim/cached')).toBe(60000); // the refresh fails: the stale value is kept
      expect(await replyLimit('lim/cached')).toBe(60000);
    }, [{ match: (u) => u.includes('lim/cached'), respond: () => new Response('no', { status: 500 }) }]);
    expect(later.urls!.filter((u) => u.includes('lim/cached')).length).toBe(1); // and not asked again at once
  } finally { clock.mockRestore(); }
});

test('a failed fetch is not tried again on the next round', async () => {
  const real = limitBudget.ms;
  limitBudget.ms = 5000;
  try {
    const urls = await withFetch([], async () => {
      expect(await replyLimit('lim/offline')).toBe(32000);
      expect(await replyLimit('lim/offline')).toBe(32000);
      expect(await replyLimit('lim/offline')).toBe(32000);
    });
    expect(urls.urls!.filter((u) => u.includes('lim/offline')).length).toBe(1);
  } finally { limitBudget.ms = real; }
});

test('a fetch that never answers costs the turn only the time budget, and the next round does not wait', async () => {
  const real = limitBudget.ms;
  limitBudget.ms = 40;
  const hang: Route = {
    match: (u) => u.includes('lim/hang'),
    respond: (_u, init) => new Promise((_, reject) => init.signal?.addEventListener('abort', () => reject(new Error('timeout')))),
  };
  try {
    const urls = await withFetch([], async () => {
      const t0 = Date.now();
      expect(await replyLimit('lim/hang')).toBe(32000);
      expect(Date.now() - t0).toBeLessThan(1000);
      await new Promise((r) => setTimeout(r, 120)); // the abandoned fetch fails in the background
      const t1 = Date.now();
      expect(await replyLimit('lim/hang')).toBe(32000);
      expect(Date.now() - t1).toBeLessThan(20);
    }, [hang]);
    expect(urls.urls!.filter((u) => u.includes('lim/hang')).length).toBe(1);
  } finally { limitBudget.ms = real; }
});

test('a 943718 limit on a 1M context stays whole for a short chat', () => {
  const real = 1048576;
  expect(X.outputLimit(943718, real, { measured: 0, estimated: 5000 })).toBe(943718);
  expect(X.outputLimit(943718, real, { measured: 5000, estimated: 0 })).toBe(943718);
});

// ---- the output limit fits the room left, and compaction ---------------------------------------------------------------

test('the room for a reply shrinks as the chat fills and never passes the real context', () => {
  const real = 1048576;
  const at = (used: number) => X.outputLimit(943718, real, { measured: used, estimated: 0 });
  expect(at(0)).toBe(943718);
  expect(at(500000)).toBeLessThan(at(100000));
  expect(at(1000000)).toBeLessThan(at(500000));
  for (let used = 0; used <= real; used += 4096) {
    const out = at(used);
    expect(out).toBeGreaterThanOrEqual(1024);
    if (used + 1024 <= real) expect(used + out).toBeLessThanOrEqual(real);
  }
});

test('compaction starts at the user\'s share less 15%, not before (85% of 50% of 1M)', () => {
  const window = 524288; // 50% of 1M
  const at = Math.floor(window * 0.85); // what the 85% of the share is
  expect(X.shouldCompact(at - 5000, window)).toBe(false);
  expect(X.shouldCompact(at + 5000, window)).toBe(true);
  // A 943718 reply limit does not count against the window.
  expect(X.shouldCompact(100000, window)).toBe(false);
});

test('no request passes the real context, at 50% and at 100% share', () => {
  const real = 1048576;
  for (const share of [0.5, 1]) {
    const window = Math.round(real * share);
    for (let used = 0; used <= real; used += 4096) {
      if (X.shouldCompact(used, window)) continue; // compacted before the request goes
      const out = X.outputLimit(943718, real, { measured: used, estimated: 0 });
      if (used + 1024 <= real) expect(used + out).toBeLessThanOrEqual(real);
    }
  }
});

// ---- harness: replies, nudges, the run of empties, no step cap ----------------------------------------------------

test('reasoning-only replies are asked again at a lower effort, and the docs read stay in the history', async () => {
  const chat = appChat();
  let result: unknown;
  const requests = await withFetch([
    reply({ calls: [{ id: 'd1', name: 'docs_read', args: '{"path":"rules.md"}' }], finish: 'tool_calls' }),
    reply({ reasoning: 'Plan: read the rules, then write app.js and index.html.', finish: 'length' }),
    reply({ calls: [{ id: 'd2', name: 'docs_read', args: '{"path":"api.md"}' }], finish: 'tool_calls' }),
    reply({ content: 'Here is what I found.' }),
  ], async () => { result = await runTurn(chat, env()); });
  expect(result).toBeNull();
  expect(requests.length).toBe(4);
  expect(requests.map((r) => r.reasoning.effort)).toEqual(['high', 'high', 'low', 'high']); // lowered after the empty reply, back to high after a working call
  expect(toolMsgs(chat, 'd1')[0].content).toBe(DOC);
  const sent = requests[2].messages.find((m: any) => m.role === 'tool' && m.tool_call_id === 'd1');
  expect(sent.content).toBe(DOC);
  const nudge = requests[2].messages.filter((m: any) => m.role === 'user').at(-1).content;
  expect(nudge.includes('Stop planning')).toBe(true);
  expect(nudge.includes('write app.js and index.html')).toBe(true);
});

test('a truncated app_write is reported as not saved, and the history keeps valid JSON', async () => {
  const chat = appChat();
  const cut = '{"path":"app.js","content":"const a = 1;\\nconst b = "';
  const requests = await withFetch([
    reply({ calls: [{ id: 'w1', name: 'app_write', args: cut }], finish: 'length' }),
    reply({ content: 'The file was not saved.' }),
  ], async () => { await runTurn(chat, env()); });
  const call = chat.messages.find((m: any) => m.role === 'assistant' && m.tool_calls)?.tool_calls[0];
  expect(call.function.arguments).toBe('{}');
  expect(() => JSON.parse(call.function.arguments)).not.toThrow();
  const rec = toolMsgs(chat, 'w1')[0];
  expect(rec._status).toBe('error');
  expect(rec.content.startsWith('Nothing was saved')).toBe(true);
  expect(rec.content.includes('at the reply length limit')).toBe(true);
  expect(rec.content.includes('300 lines')).toBe(true);
  const sentCall = requests[1].messages.find((m: any) => m.tool_calls)?.tool_calls[0];
  expect(() => JSON.parse(sentCall.function.arguments)).not.toThrow();
  expect(requests[1].reasoning.effort).toBe('low');
});

test('a malformed (not cut off) call says so too', async () => {
  const chat = appChat();
  await withFetch([
    reply({ calls: [{ id: 'w2', name: 'app_write', args: '{"path": nope' }], finish: 'tool_calls' }),
    reply({ content: 'Sorry, I will not write it.' }),
  ], async () => { await runTurn(chat, env()); });
  const rec = toolMsgs(chat, 'w2')[0];
  expect(rec.content.includes('not valid JSON')).toBe(true);
  expect(rec.content.includes('Nothing was saved')).toBe(true);
});

test('docs read stay whole through empty replies and a progress step', async () => {
  const chat = appChat();
  let result: unknown;
  const requests = await withFetch([
    reply({ calls: [{ id: 'd1', name: 'docs_read', args: '{"path":"rules.md"}' }], finish: 'tool_calls' }),
    reply({ finish: 'stop' }),
    reply({ finish: 'stop' }),
    reply({ calls: [{ id: 'd3', name: 'docs_read', args: '{"path":"more.md"}' }], finish: 'tool_calls' }),
    reply({ finish: 'stop' }),
    reply({ finish: 'stop' }),
    reply({ content: 'Done for now.' }),
  ], async () => { result = await runTurn(chat, env()); });
  expect(result).toBeNull();
  expect(requests.length).toBe(7);
  expect(requests.at(-1).messages.find((m: any) => m.tool_call_id === 'd1').content).toBe(DOC);
  expect(toolMsgs(chat, 'd1')[0].content.startsWith('[cleared]')).toBe(false);
});

test('three consecutive empty replies end the turn; two, then progress, then two do not', async () => {
  const thinking = Array.from({ length: 200 }, (_, i) => `Idea ${i} about the level ${i * 7} and its enemies. `).join('');
  let error: any;
  const three = await withFetch(Array.from({ length: 3 }, () => reply({ reasoning: thinking, finish: 'length' })), async () => {
    try { await runTurn(appChat(), env()); } catch (e) { error = e; }
  });
  expect(three.length).toBe(3);
  expect(error.message.includes('whole reply limit')).toBe(true);
  expect(error.message.includes('lower thinking effort')).toBe(true);
  expect(error.message.includes('3 times in a row')).toBe(true);
  expect(three.slice(1).every((r) => r.reasoning.effort === 'low')).toBe(true);

  const chat = appChat();
  let result: unknown;
  const runs = await withFetch([
    reply({ finish: 'stop' }),
    reply({ finish: 'stop' }),
    reply({ calls: [{ id: 'p1', name: 'docs_read', args: '{"path":"a.md"}' }], finish: 'tool_calls' }),
    reply({ finish: 'stop' }),
    reply({ finish: 'stop' }),
    reply({ content: 'Done.' }),
  ], async () => { result = await runTurn(chat, env()); });
  expect(result).toBeNull();
  expect(runs.map((r) => r.reasoning.effort)).toEqual(['high', 'low', 'low', 'high', 'low', 'low']);
});

test('an empty reply that is not cut off gives the plain error with the count', async () => {
  let error: any;
  const requests = await withFetch(Array.from({ length: 3 }, () => reply({ finish: 'stop' })), async () => {
    try { await runTurn(appChat(), env()); } catch (e) { error = e; }
  });
  expect(requests.length).toBe(3);
  expect(error.message).toBe('The model returned an empty reply 3 times in a row (no text and no tool calls). Try again, or pick another model.');
});

test('there is no step cap: 300 different calls in one turn', async () => {
  const chat = appChat();
  const script = Array.from({ length: 300 }, (_, i) => reply({ calls: [{ id: `c${i}`, name: 'docs_read', args: `{"path":"part-${i}.md"}` }], finish: 'tool_calls' }));
  let result: unknown;
  const requests = await withFetch([...script, reply({ content: 'All read.' })], async () => { result = await runTurn(chat, env()); });
  expect(result).toBeNull();
  expect(requests.length).toBe(301);
  const reads = chat.messages.filter((m: any) => m.role === 'tool');
  expect(reads.length).toBe(300);
  expect(reads.every((m: any) => !m.content.startsWith('[cleared]') && m.content.length >= 2000)).toBe(true);
});

test('text that only announces the work gets one nudge; a question ends the turn', async () => {
  const chat = appChat();
  const requests = await withFetch([
    reply({ content: 'Let me create the files now.' }),
    reply({ content: 'Which colours do you want?' }),
  ], async () => { await runTurn(chat, env()); });
  expect(requests.length).toBe(2);
  const nudge = requests[1].messages.filter((m: any) => m.role === 'user').at(-1).content;
  expect(nudge.includes('Do it now')).toBe(true);

  const asked = appChat();
  const again = await withFetch([reply({ content: 'Which colours do you want?' })], async () => { await runTurn(asked, env()); });
  expect(again.length).toBe(1);
});

test('text cut off by the length limit before any change is continued', async () => {
  const chat = appChat();
  const requests = await withFetch([
    reply({ content: 'I have looked at the', finish: 'length' }),
    reply({ content: 'Done.' }),
  ], async () => { await runTurn(chat, env()); });
  expect(requests.length).toBe(2);
  expect(requests[1].messages.at(-1).content.includes('cut off by the length limit')).toBe(true);
});

test('a broken call skipped after a new app starts gets empty arguments too', async () => {
  const chat = appChat();
  const broken = '{"path":"app.js","content":"const a = ';
  let result: unknown;
  await withFetch([
    reply({ calls: [{ id: 'b1', name: 'build_app', args: '{"name":"Game"}' }, { id: 'w9', name: 'app_write', args: broken }], finish: 'length' }),
  ], async () => { result = await runTurn(chat, env()); });
  expect(result).toBeNull();
  const call = chat.messages.find((m: any) => m.role === 'assistant' && m.tool_calls)?.tool_calls[1];
  expect(call.function.arguments).toBe('{}');
  expect(() => JSON.parse(call.function.arguments)).not.toThrow();
  expect(toolMsgs(chat, 'w9')[0].content.startsWith('skipped: the turn ended because a new app was started')).toBe(true);
});

test('an empty reply after reads gets the end of the lost thinking in its nudge', async () => {
  const chat = appChat();
  const thinking = Array.from({ length: 120 }, (_, i) => `Check file ${i} for the spawn table. `).join('');
  const requests = await withFetch([
    reply({ calls: [{ id: 'l1', name: 'docs_read', args: '{"path":"a.md"}' }], finish: 'tool_calls' }),
    reply({ reasoning: thinking, finish: 'stop' }),
    reply({ content: 'Done.' }),
  ], async () => { await runTurn(chat, env()); });
  const nudge = requests[2].messages.filter((m: any) => m.role === 'user').at(-1).content;
  expect(nudge.startsWith('You only read or listed files')).toBe(true);
  expect(nudge.includes('The end of the thinking you lost:')).toBe(true);
  expect(nudge.includes('Check file 119 for the spawn table.')).toBe(true);
});

// ---- complete(): refusals, credits, retries -------------------------------------------------------------------------

test('a reply length the provider refuses steps down, and the length that worked is kept for the model', async () => {
  const requests = await withFetch([
    { status: 400, message: 'max_tokens is too large: 65536. This model supports at most 16384 completion tokens' },
    { status: 400, message: 'max_tokens is too large: 16384. This model supports at most 8192 completion tokens' },
    reply({ content: 'first' }),
    reply({ content: 'second' }),
  ], async () => {
    expect((await complete({ key: 'k', model: 'fallback/steps', messages: [], maxTokens: 65536 } as any)).content).toBe('first');
    expect((await complete({ key: 'k', model: 'fallback/steps', messages: [], maxTokens: 65536 } as any)).content).toBe('second');
  });
  expect(requests.map((r) => r.max_tokens)).toEqual([65536, 16384, 8192, 8192]);
  const other = await withFetch([reply({ content: 'x' })], async () => { await complete({ key: 'k', model: 'fallback/other-steps', messages: [], maxTokens: 65536 } as any); });
  expect(other[0].max_tokens).toBe(65536);
});

test('a refusal that is no limit is not retried, and a context refusal stays a context error', async () => {
  let error: any;
  const once = await withFetch([{ status: 400, message: 'Model not found' }], async () => {
    try { await complete({ key: 'k', model: 'fallback/none', messages: [], maxTokens: 65536 } as any); } catch (e) { error = e; }
  });
  expect(once.length).toBe(1);
  expect(error.kind).toBe('other');

  const context = await withFetch([{ status: 400, message: "This model's maximum context length is 8000 tokens. You requested 65536 output tokens." }], async () => {
    try { await complete({ key: 'k', model: 'fallback/ctx', messages: [], maxTokens: 65536 } as any); } catch (e) { error = e; }
  });
  expect(context.length).toBe(1);
  expect(error.kind).toBe('context');
});

test('a maximum output token message is not taken for a context problem', async () => {
  let error: any;
  const refuse = { status: 400, message: 'Maximum output tokens exceeded for this model' };
  const requests = await withFetch([refuse, refuse, refuse], async () => {
    try { await complete({ key: 'k', model: 'fallback/out', messages: [], maxTokens: 65536 } as any); } catch (e) { error = e; }
  });
  expect(requests.length).toBe(3);
  expect(error.kind).toBe('limit');
});

test('a limit refusal shows OpenRouter\'s own message', async () => {
  let error: any;
  await withFetch([
    { status: 400, message: 'max_tokens is too large: 65536. This model supports at most 16384 completion tokens' },
    { status: 400, message: 'max_tokens is too large: 16384. This model supports at most 8192 completion tokens' },
    { status: 404, message: 'No endpoints found that can handle the requested parameters for fallback/nowhere.' },
  ], async () => {
    try { await complete({ key: 'k', model: 'fallback/nowhere', messages: [], maxTokens: 65536 } as any); } catch (e) { error = e; }
  });
  expect(error.kind).toBe('limit');
  expect(error.message.includes('No endpoints found that can handle the requested parameters for fallback/nowhere.')).toBe(true);
});

test('a 402 that names the tokens the account can afford is asked again once with that many', async () => {
  const requests = await withFetch([
    { status: 402, message: 'This request requires more credits, or fewer max_tokens. You requested up to 65536 tokens, but can only afford 4096.' },
    reply({ content: 'short' }),
  ], async () => {
    expect((await complete({ key: 'k', model: 'fallback/credits', messages: [], maxTokens: 65536 } as any)).content).toBe('short');
  });
  expect(requests.map((r) => r.max_tokens)).toEqual([65536, 4096]);
});

test('a 402 that can afford less than 4096 keeps the credits error', async () => {
  let error: any;
  const requests = await withFetch([{ status: 402, message: 'can only afford 2000' }], async () => {
    try { await complete({ key: 'k', model: 'fallback/poor', messages: [], maxTokens: 65536 } as any); } catch (e) { error = e; }
  });
  expect(requests.length).toBe(1);
  expect(error.kind).toBe('credits');
});

test('a Retry-After longer than a minute ends the request and says how long', async () => {
  let error: any;
  const requests = await withFetch([{ status: 429, message: 'slow down', headers: { 'retry-after': '120' } }], async () => {
    try { await complete({ key: 'k', model: 'fallback/rate', messages: [] } as any); } catch (e) { error = e; }
  });
  expect(requests.length).toBe(1);
  expect(error.kind).toBe('rate');
  expect(error.message.includes('120 seconds')).toBe(true);
});

test('a server error is tried again after 2 seconds', async () => {
  const requests = await withFetch([{ status: 503, message: 'busy' }, reply({ content: 'back' })], async () => {
    expect((await complete({ key: 'k', model: 'fallback/busy', messages: [] } as any)).content).toBe('back');
  });
  expect(requests.length).toBe(2);
}, 10000);

// ---- compaction: the summary's effort and limit, and its transcript retry -----------------------------------------------

test('the summary goes at the lowest effort with at least 32000 tokens, and is asked again as a transcript when empty', async () => {
  const chat: any = appChat('start');
  chat.messages = [];
  for (let i = 0; i < 20; i++) {
    chat.messages.push({ role: 'user', content: `request ${i} ${'u'.repeat(6000)}` });
    chat.messages.push({ role: 'assistant', content: `answer ${i} ${'a'.repeat(6000)}` });
  }
  chat.messages.splice(10, 0, { role: 'assistant', content: '', tool_calls: [{ id: 'big', type: 'function', function: { name: 'read', arguments: '{}' } }] }, { role: 'tool', tool_call_id: 'big', content: 'x'.repeat(10000), _name: 'read' });
  const original = chat.messages.slice();
  const requests = await withFetch([reply({ finish: 'stop' }), reply({ content: 'Summary of work.' })], async () => {
    await compact(chat, 'k', new AbortController().signal);
  });
  expect(requests.length).toBe(2);
  expect(requests[0].reasoning.effort).toBe('low');
  expect(requests[0].max_tokens).toBe(32000);
  expect(requests[0].tools.length).toBeGreaterThan(0); // the message form
  expect(requests[1].tools).toBeUndefined(); // the transcript form
  const transcript = requests[1].messages.at(-1).content as string;
  expect(transcript.includes('[User]:')).toBe(true);
  expect(transcript.includes('characters omitted')).toBe(true);
  expect(chat.messages[0]._summary).toBe(true);
  expect(chat.messages[0].content.includes('Summary of work.')).toBe(true);
  const tail = chat.messages.slice(1);
  expect(tail.length).toBeGreaterThan(0);
  expect(tail.at(-1)).toEqual(original.at(-1));
});

test('the summary\'s output limit is the room left on a small window', () => {
  // A 64k window still folds and keeps the tail at a fifth of it.
  expect(X.keepRecentFor(64000)).toBe(12800);
  expect(X.keepRecentFor(1048576)).toBe(15000);
});

// ---- the rest: reasoning in a tool loop, old chats, the lowest effort ----------------------------------------------------

test('reasoning goes back within the turn, as reasoning_details when there are any, and never to another model', async () => {
  const chat = appChat();
  const details = [
    { index: 0, type: 'reasoning.text', text: 'Think ' },
    { index: 0, type: 'reasoning.text', text: 'hard', signature: 'sig-1' },
  ];
  const requests = await withFetch([
    reply({ reasoning: 'Think hard', details, calls: [{ id: 'd1', name: 'docs_read', args: '{"path":"a.md"}' }], finish: 'tool_calls' }),
    reply({ content: 'Done.' }),
  ], async () => { await runTurn(chat, env()); });
  const sent = requests[1].messages.find((m: any) => m.role === 'assistant' && m.tool_calls);
  expect(sent.reasoning).toBeUndefined();
  expect(sent.reasoning_details).toEqual([{ index: 0, type: 'reasoning.text', text: 'Think hard', signature: 'sig-1' }]);
  expect(chat.messages.find((m: any) => m.role === 'assistant' && m.tool_calls)._reasoning_details).toEqual([{ index: 0, type: 'reasoning.text', text: 'Think hard', signature: 'sig-1' }]);

  const plain = [
    { role: 'user', content: 'a' },
    { role: 'assistant', content: '', _model: 'x/one', _reasoning: 'old thoughts', _step: { finish: 'stop' }, tool_calls: [{ id: 'c', type: 'function', function: { name: 'docs_read', arguments: '{}' } }] },
    { role: 'tool', tool_call_id: 'c', content: 'r', _name: 'docs_read' },
    { role: 'user', content: 'b' },
    { role: 'assistant', content: 'now', _model: 'x/one', _reasoning: 'this turn' },
  ];
  const sameModel = apiMessages({ messages: plain }, 'x/one', 'my-app');
  expect(sameModel[2].reasoning).toBe('old thoughts'); // an earlier finished reply: sent again
  expect(sameModel[5].reasoning).toBe('this turn');
  const otherModel = apiMessages({ messages: plain }, 'x/two', 'my-app');
  expect(otherModel.some((m: any) => m.reasoning !== undefined)).toBe(false);
});

test('old chats without the new fields are fine', async () => {
  const old = [{ role: 'user', content: 'hi' }, { role: 'assistant', content: 'hello', tool_calls: undefined }];
  expect(X.estimateRequest(old, [], 'sys')).toBeGreaterThan(0);
  expect((apiMessages({ messages: old }, 'x/one', 'my-app')[2] as any).reasoning).toBeUndefined();
});

test('the lowest effort is the lowest one the model takes, not none', () => {
  expect(lowestEffort(DEFAULT_MODEL)).toBe('low');
  expect(lowestEffort('never/heard-of')).toBe('minimal');
});

test('the default limit fallback is still exported for the models that know nothing', () => {
  expect(M.LIMIT_FALLBACK).toBe(32000);
});

const { RepeatGuard } = await import(mod('repeat-guard'));

test('the thinking of a dropped empty reply does not count as context', async () => {
  const chat = appChat();
  const usage = `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 20000, completion_tokens: 900000 } })}\n\n`;
  await withFetch([
    usage + reply({ reasoning: 'thinking', finish: 'length' }),
    reply({ content: 'The answer.' }),
  ], async () => { await runTurn(chat, env()); });
  expect(chat.contextTokens).toBe(20000);
  expect(chat.messages.some((m: any) => m._summary)).toBe(false);
});

test('repeats: a passing check and re-reads are fine between changes; the same failing check still stops', () => {
  const g = new RepeatGuard();
  for (let i = 0; i < 20; i++) {
    expect(g.check('app_verify', '{}', 'PASS in the sandbox').stop).toBeUndefined();
    expect(g.check('app_read', '{"path":"main.js"}', 'same').stop).toBeUndefined();
    g.changed('app_write', JSON.stringify({ path: 'main.js', content: `v${i}` }));
  }
  let stop;
  for (let i = 0; i < 4; i++) { stop = g.check('app_verify', '{}', 'FAIL: 1 lint error(s)').stop; g.changed('app_write', JSON.stringify({ path: 'main.js', content: `x${i}` })); }
  expect(stop).toContain('I stopped');
  const same = new RepeatGuard();
  for (let i = 0; i < 4; i++) { const a = JSON.stringify({ path: 'a.js', content: 'same' }); same.changed('app_write', a); stop = same.check('app_write', a, 'Wrote a.js').stop; }
  expect(stop).toContain('I stopped');
});

test('a turn in which every call fails ends, although there is no step cap', async () => {
  const chat = appChat();
  const script = Array.from({ length: 40 }, (_, i) => reply({ calls: [{ id: `f${i}`, name: 'no_such_tool', args: `{"n":${i}}` }], finish: 'tool_calls' }));
  const requests = await withFetch(script, async () => { await runTurn(chat, env()); });
  expect(requests.filter((r: any) => r?.messages).length).toBe(10);
  expect(chat.messages.at(-1).content).toContain('10 steps in a row failed');
});

// ---- repeat guard: a change resets what it touched; ping-pong between versions -----------------------------------------

const write = (g: any, path: string, content: string) => {
  const args = JSON.stringify({ path, content });
  g.changed('app_write', args);
  return g.check('app_write', args, `Wrote ${path}`);
};

test('a file restored to an earlier version is not a repeat of the write before the change', () => {
  const g = new RepeatGuard();
  for (const c of ['A', 'B', 'A', 'B', 'A', 'B', 'A']) expect(write(g, 'main.js', c)).toEqual({});
  expect(write(g, 'main.js', 'A').note).toContain('5 times'); // the same version a 5th time: switching, not a fresh write
});

test('the same write again with nothing between is still noted, and a change to another file does not reset it', () => {
  const g = new RepeatGuard();
  expect(write(g, 'main.js', 'A')).toEqual({});
  expect(write(g, 'main.js', 'A').note).toContain('nothing changed');
  write(g, 'other.js', 'X');
  expect(write(g, 'main.js', 'A').note).toContain('nothing changed (3 times now)');
  expect(write(g, 'main.js', 'A').stop).toContain('I stopped');
});

test('a change to a folder forgets the writes of the files in it', () => {
  const g = new RepeatGuard();
  expect(write(g, 'src/a.js', 'A')).toEqual({});
  g.changed('delete', JSON.stringify({ path: 'src' }));
  expect(write(g, 'src/a.js', 'A')).toEqual({});
});

test('app_edit: the same edit with nothing between is a repeat; with a write to the file between, it is not', () => {
  const g = new RepeatGuard();
  const edit = JSON.stringify({ path: 'main.js', old_text: 'x', new_text: 'y' });
  g.changed('app_edit', edit);
  expect(g.check('app_edit', edit, 'Edited main.js')).toEqual({});
  g.changed('app_edit', edit);
  expect(g.check('app_edit', edit, 'Edited main.js').note).toContain('app_edit returned exactly this result 2 times');
  write(g, 'main.js', 'B');
  g.changed('app_edit', edit);
  expect(g.check('app_edit', edit, 'Edited main.js')).toEqual({});
});

test('writing the same content to a file again and again, with other changes between: noted from the 5th, stopped at the 8th', () => {
  const g = new RepeatGuard();
  const outs: any[] = [];
  for (let i = 1; i <= 15; i++) outs.push(write(g, 'main.js', i % 2 ? 'A' : 'B'));
  expect(outs.slice(0, 8).every((o) => o.note === undefined && o.stop === undefined)).toBe(true);
  expect(outs[8].note).toContain('written this exact content to main.js 5 times');
  expect(outs.slice(0, 14).some((o) => o.stop)).toBe(false);
  expect(outs[14].stop).toContain('8 times');
});

test('a turn that keeps switching a file between two versions gets the note in the result, then ends', async () => {
  const chat = appChat();
  const script = Array.from({ length: 15 }, (_, i) => reply({ calls: [{ id: `s${i}`, name: 'app_write', args: JSON.stringify({ path: 'main.js', content: i % 2 ? 'A' : 'B' }) }], finish: 'tool_calls' }));
  let result: unknown;
  const requests = await withFetch(script, async () => { result = await runTurn(chat, env()); });
  expect(result).toBeNull();
  expect(requests.length).toBe(15);
  expect(toolMsgs(chat, 's8')[0].content).toContain('note: you have written this exact content to main.js 5 times');
  expect(chat.messages.at(-1).content).toContain('I stopped');
});

// ---- reasoning of earlier replies: sent, counted, and the count is only used for the model that made it -------------

test('reasoning of an earlier finished reply is sent and estimated; an unfinished one is neither', () => {
  const thinking = 'Plan the level layout in detail. '.repeat(200);
  const messages: any[] = [
    { role: 'user', content: 'first' },
    { role: 'assistant', content: 'one', tool_calls: [{ id: 'd1', type: 'function', function: { name: 'docs_read', arguments: '{"path":"a.md"}' } }], _model: DEFAULT_MODEL, _reasoning: thinking, _step: { finish: 'tool_calls' } },
    { role: 'tool', tool_call_id: 'd1', content: 'read', _name: 'docs_read' },
    { role: 'user', content: 'second' },
    { role: 'assistant', content: 'half', _reasoning: thinking }, // broke off: no model, no step
    { role: 'user', content: 'third' },
  ];
  const sent = apiMessages({ messages }, DEFAULT_MODEL, 'my-app');
  expect(sent[2].reasoning).toBe(thinking);
  expect(sent[5].reasoning).toBeUndefined();
  expect(X.sendsReasoning(messages[4], DEFAULT_MODEL, false)).toBe(false);
  expect(X.sendsReasoning({ role: 'assistant', _model: DEFAULT_MODEL, _reasoning: 'x', _step: { finish: null } }, DEFAULT_MODEL, true)).toBe(false);
  const withIt = X.estimateRequest(messages, [], '', DEFAULT_MODEL);
  const without = X.estimateRequest(messages.map((m) => (m._model ? { ...m, _model: 'x/other' } : m)), [], '', DEFAULT_MODEL);
  expect(withIt - without).toBe(Math.ceil(thinking.length / 4));
  expect(X.estimateRequest([messages[4]], [], '', DEFAULT_MODEL)).toBe(X.estimateRequest([{ role: 'assistant', content: 'half' }], [], '', DEFAULT_MODEL));
});

test('the next request carries the reasoning of an earlier reply, and its count is the provider\'s', async () => {
  const chat = appChat('first');
  const thinking = Array.from({ length: 200 }, (_, i) => `Idea ${i} about the level ${i * 7} and its enemies. `).join('');
  const usage = `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 3000, completion_tokens: 2000 } })}\n\n`;
  await withFetch([usage + reply({ reasoning: thinking, calls: [{ id: 'd1', name: 'docs_read', args: '{"path":"a.md"}' }], finish: 'tool_calls' }), reply({ content: 'Read.' })], async () => { await runTurn(chat, env()); });
  expect(chat.contextModel).toBe(DEFAULT_MODEL);
  chat.messages.push({ role: 'user', content: 'second' });
  expect(promptTokens(chat).measured).toBe(5000);
  const requests = await withFetch([reply({ content: 'Done.' })], async () => { await runTurn(chat, env()); });
  const sent = requests[0].messages.find((m: any) => m.role === 'assistant' && m.tool_calls);
  expect(sent.reasoning).toBe(thinking);
});

test('a model switch re-estimates the chat: the count of the other model is not used', () => {
  const chat: any = { id: 'c', model: 'x/one', effort: 'high', workspace: 'my-app', messages: [{ role: 'user', content: 'hi' }, { role: 'assistant', content: 'hello', _model: 'x/one', _step: { finish: 'stop' }, _reasoning: 'r'.repeat(4000) }], contextTokens: 5000, contextAt: 2, contextModel: 'x/one' };
  expect(promptTokens(chat).measured).toBe(5000);
  chat.model = 'x/two';
  const other = promptTokens(chat);
  expect(other.measured).toBe(0);
  expect(other.estimated).toBe(X.estimateRequest(chat.messages, toolDefs(chat), systemPrompt('my-app'), 'x/two'));
});

test('the estimate for the next request is within 25% of what apiMessages really sends, on both workspaces', () => {
  const thinking = 'Weigh the spawn rate against the level length. '.repeat(150);
  const chat: any = appChat('first');
  chat.messages = [
    { role: 'user', content: 'first' },
    { role: 'assistant', content: '', tool_calls: [{ id: 'r1', type: 'function', function: { name: 'app_read', arguments: '{"path":"main.js"}' } }], _model: DEFAULT_MODEL, _reasoning: thinking, _step: { finish: 'tool_calls' } },
    { role: 'tool', tool_call_id: 'r1', content: 'code '.repeat(600), _name: 'app_read' },
    { role: 'assistant', content: 'Fixed it.', _model: DEFAULT_MODEL, _reasoning: thinking, _reasoning_details: [{ type: 'reasoning.text', text: thinking, signature: 'sig' }], _step: { finish: 'stop' } },
    { role: 'user', content: 'second' },
    { role: 'assistant', content: 'half', _reasoning: thinking },
    { role: 'user', content: 'third' },
  ];
  for (const ws of ['home', 'my-app']) {
    chat.workspace = ws;
    const sent = apiMessages({ messages: chat.messages }, DEFAULT_MODEL, ws);
    const real = JSON.stringify({ messages: sent, tools: toolDefs(chat) }).length / 4;
    const est = X.estimateRequest(chat.messages, toolDefs(chat), systemPrompt(ws), DEFAULT_MODEL);
    expect(est / real).toBeGreaterThan(0.75);
    expect(est / real).toBeLessThan(1.25);
  }
});

// ---- the request log (chat.steps) --------------------------------------------------------------------------------------

const usageFrame = (usage: object, extra: object = {}) => `data: ${JSON.stringify({ choices: [], usage, ...extra })}\n\n`;

test('the request log records each request: ok, empty, retried, and the summary requests, and survives a fold', async () => {
  const chat = appChat();
  const first = usageFrame({ prompt_tokens: 1200, completion_tokens: 300, cost: 0.002, prompt_tokens_details: { cached_tokens: 1000 }, completion_tokens_details: { reasoning_tokens: 200 } }, { id: 'gen-1', provider: 'Acme' });
  await withFetch([
    first + reply({ calls: [{ id: 'd1', name: 'docs_read', args: '{"path":"rules.md"}' }], finish: 'tool_calls' }),
    reply({ finish: 'stop' }),
    { status: 400, message: 'max_tokens is too large: 65536. This model supports at most 16384 completion tokens' },
    reply({ content: 'Done.' }),
  ], async () => { await runTurn(chat, env()); });
  const [ok, empty, retried] = chat.steps;
  expect(chat.steps.length).toBe(3);
  expect(ok).toMatchObject({ kind: 'turn', model: DEFAULT_MODEL, effort: 'high', provider: 'Acme', id: 'gen-1', finish: 'tool_calls', result: 'tools', prompt: 1200, cached: 1000, completion: 300, reasoning: 200, cost: 0.002, retries: 0, tools: [{ name: 'docs_read', path: 'rules.md', status: 'ok' }] });
  expect(typeof ok.at).toBe('string');
  expect(typeof ok.firstMs).toBe('number');
  expect(empty).toMatchObject({ kind: 'turn', result: 'empty', finish: 'stop', tools: [] });
  expect(retried).toMatchObject({ result: 'text', retries: 1, maxTokens: 16384 });
  expect(retried.error).toBeUndefined();

  const failed = appChat('again');
  let error: any;
  await withFetch([{ status: 400, message: 'Model not found' }], async () => { try { await runTurn(failed, env()); } catch (e) { error = e; } });
  expect(error.kind).toBe('other');
  expect(failed.steps).toMatchObject([{ kind: 'turn', result: 'error', error: { kind: 'other', message: 'Model not found' } }]);

  const long: any = appChat('start');
  long.messages = [];
  for (let i = 0; i < 20; i++) { long.messages.push({ role: 'user', content: `request ${i} ${'u'.repeat(6000)}` }, { role: 'assistant', content: `answer ${i} ${'a'.repeat(6000)}` }); }
  long.steps = chat.steps.slice();
  await withFetch([reply({ finish: 'stop' }), reply({ content: 'Summary of work.' })], async () => { await compact(long, 'k', new AbortController().signal); });
  expect(long.messages[0]._summary).toBe(true);
  expect(long.steps.length).toBe(5);
  expect(long.steps.slice(0, 3)).toEqual(chat.steps);
  expect(long.steps.slice(3).map((s: any) => [s.kind, s.result])).toEqual([['summary', 'empty'], ['summary', 'text']]);
});

test('the request log keeps no message text, no tool argument but the path, and no key', async () => {
  const key = 'sk-or-test-key-0123456789abcdef';
  const chat = appChat('SECRET-USER-WORDS');
  await withFetch([
    reply({ reasoning: 'SECRET-THINKING', content: 'SECRET-REPLY-TEXT', calls: [{ id: 'w1', name: 'app_write', args: JSON.stringify({ path: 'main.js', content: 'SECRET-FILE' }) }], finish: 'tool_calls' }),
    reply({ content: 'Done.' }),
  ], async () => { await runTurn(chat, { ...env(), key }); });
  const text = JSON.stringify(chat.steps);
  for (const secret of ['SECRET', key]) expect(text.includes(secret)).toBe(false);
  expect(chat.steps[0].tools).toEqual([{ name: 'app_write', path: 'main.js', status: 'ok', ms: chat.steps[0].tools[0].ms }]);
});

// ---- the chat store: the log saves with the chat, and a new chat does not copy it -----------------------------------

test('state keeps the request log with the chat, and a new chat from another one starts without it', async () => {
  const saved: any[] = [];
  mock.module(mod('db'), () => ({ allChats: async () => [], putChat: async (c: any) => { saved.push(structuredClone(c)); }, delChat: async () => undefined, getKv: async () => undefined, setKv: async () => undefined }));
  const S = await import(mod('state'));
  const chat = S.addChat('home');
  chat.messages.push({ role: 'user', content: 'hi' });
  chat.steps.push({ kind: 'turn', result: 'text', ms: 5 });
  await S.saveNow(chat);
  expect(saved.at(-1).steps).toEqual([{ kind: 'turn', result: 'text', ms: 5 }]);
  const next = S.addChat('home');
  expect(next).not.toBe(chat);
  expect(next.steps).toEqual([]);
});

test('the tail kept by a fold counts the reasoning that is sent with it', () => {
  const long = { role: 'assistant', content: 'ok', _model: 'm', _reasoning: 'r'.repeat(80000), _step: { finish: 'stop' } };
  const msgs = [{ role: 'user', content: 'a' }, { role: 'assistant', content: 'b', _model: 'm', _step: { finish: 'stop' } }, { role: 'user', content: 'c' }, long, { role: 'user', content: 'd' }];
  expect(X.tailStart(msgs, 15000, 'm')).toBe(3);
  expect(X.tailStart(msgs, 15000, 'other')).toBe(0);
});

// ---- app_look: screenshots in the request, the estimate, the chat's log and the repeat guard -----------------------------

const SHOT_NOTE = X.OLD_SHOT_NOTE;
const pictureMessages = (sent: any[]) => sent.filter((m) => Array.isArray(m.content) && m.content.some((p: any) => p.type === 'image_url'));
const lookCall = (id: string) => ({ id, type: 'function', function: { name: 'app_look', arguments: '{}' } });

test('app_look: this turn\'s screenshots go in one user message right after their tool results; older ones become a note', () => {
  const chat: any = appChat('look');
  chat.messages = [
    { role: 'user', content: 'first' },
    { role: 'assistant', content: '', tool_calls: [lookCall('a'), { id: 'b', type: 'function', function: { name: 'app_verify', arguments: '{}' } }], _model: DEFAULT_MODEL, _step: { finish: 'tool_calls' } },
    { role: 'tool', tool_call_id: 'a', content: 'old look', _name: 'app_look', _images: ['data:image/jpeg;base64,T0xE'] },
    { role: 'tool', tool_call_id: 'b', content: 'PASS', _name: 'app_verify' },
    { role: 'assistant', content: 'Looks fine.', _model: DEFAULT_MODEL, _step: { finish: 'stop' } },
    { role: 'user', content: 'now' },
    { role: 'assistant', content: '', tool_calls: [lookCall('c'), lookCall('d')], _model: DEFAULT_MODEL, _step: { finish: 'tool_calls' } },
    { role: 'tool', tool_call_id: 'c', content: 'new look', _name: 'app_look', _images: ['data:image/jpeg;base64,TkVX'] },
    { role: 'tool', tool_call_id: 'd', content: 'new look 2', _name: 'app_look', _images: ['data:image/jpeg;base64,TkVX2'] },
  ];
  const sent = apiMessages({ messages: chat.messages }, DEFAULT_MODEL, 'my-app');
  // The current turn's two pictures: one user message, straight after the second tool result, with the label before each.
  const idx = sent.findIndex((m: any) => m.role === 'tool' && m.tool_call_id === 'd');
  expect(sent[idx + 1].role).toBe('user');
  expect(sent[idx + 1].content).toEqual([
    { type: 'text', text: 'Screenshot from app_look:' }, { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,TkVX' } },
    { type: 'text', text: 'Screenshot from app_look:' }, { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,TkVX2' } },
  ]);
  // The earlier turn's picture is a note in its own place, never an image, and nothing private is sent.
  const earlier = sent.findIndex((m: any) => m.role === 'tool' && m.tool_call_id === 'b');
  expect(sent[earlier + 1].content).toEqual([{ type: 'text', text: SHOT_NOTE }]);
  expect(pictureMessages(sent).length).toBe(1);
  expect(JSON.stringify(sent).includes('T0xE')).toBe(false);
  expect(JSON.stringify(sent).includes('_images')).toBe(false);
  // The user's own messages are untouched: no label was added to them.
  // Only the two user messages of the chat, and the two pictures' messages: the user's own text is not changed.
  expect(sent.filter((m: any) => m.role === 'user' && typeof m.content === 'string').map((m: any) => m.content)).toEqual(['first', 'now']);
});

test('app_look: a model that cannot see gets no picture and no note; the stored chat keeps the picture', () => {
  const chat: any = appChat('look');
  chat.messages = [
    { role: 'user', content: 'look' },
    { role: 'assistant', content: '', tool_calls: [lookCall('a')], _model: 'text/only', _step: { finish: 'tool_calls' } },
    { role: 'tool', tool_call_id: 'a', content: 'Screen 360x780.', _name: 'app_look', _images: [SHOT] },
  ];
  const sent = apiMessages({ messages: chat.messages }, 'text/only', 'my-app');
  expect(pictureMessages(sent).length).toBe(0);
  expect(sent.some((m: any) => m.role === 'user' && Array.isArray(m.content))).toBe(false);
  expect(chat.messages[2]._images).toEqual([SHOT]);
});

test('app_look: the estimate counts exactly the pictures and labels that are sent, and none for a model that cannot see', () => {
  const chat: any = appChat('look');
  chat.messages = [
    { role: 'user', content: 'look' },
    { role: 'assistant', content: '', tool_calls: [lookCall('a'), lookCall('b')], _model: DEFAULT_MODEL, _step: { finish: 'tool_calls' } },
    { role: 'tool', tool_call_id: 'a', content: 'one', _name: 'app_look', _images: [SHOT, SHOT] },
    { role: 'tool', tool_call_id: 'b', content: 'two', _name: 'app_look', _images: [SHOT] },
  ];
  const plain = chat.messages.map((m: any) => { const { _images, ...rest } = m; return rest; });
  const sentImages = JSON.stringify(apiMessages({ messages: chat.messages }, DEFAULT_MODEL, 'my-app')).split('"type":"image_url"').length - 1;
  expect(sentImages).toBe(3);
  const IMAGE_TOKENS = 1600; // context.js
  const labels = 3 * Math.ceil(X.SHOT_LABEL.length / 4); // one label before each picture, estimated as text
  const withPictures = X.estimateRequest(chat.messages, [], '', DEFAULT_MODEL);
  const without = X.estimateRequest(plain, [], '', DEFAULT_MODEL);
  expect(withPictures - without).toBe(sentImages * IMAGE_TOKENS + labels);
  expect(X.estimateRequest(chat.messages, [], '', 'text/only')).toBe(X.estimateRequest(plain, [], '', 'text/only'));
});

test('app_look: a run of app_look in a turn sends its pictures, and the chat log keeps no picture data', async () => {
  const chat = appChat('look at it');
  const requests = await withFetch([
    reply({ calls: [{ id: 'l1', name: 'app_look', args: '{"steps":[{"wait":10}]}' }] }),
    reply({ content: 'It looks right.' }),
  ], async () => { await runTurn(chat, env()); });
  const rec = toolMsgs(chat, 'l1')[0];
  expect(rec.content.includes('Screenshot: attached on the next message.')).toBe(true);
  expect(rec.content.includes('base64')).toBe(false);
  expect(rec._images).toEqual([SHOT]);
  // The second request carries the picture after the tool result, as this turn's.
  const sent = requests[1].messages;
  const at = sent.findIndex((m: any) => m.role === 'tool' && m.tool_call_id === 'l1');
  expect(sent[at + 1].content[1]).toEqual({ type: 'image_url', image_url: { url: SHOT } });
  // The log of requests has the tool's name and status, never the picture.
  expect(JSON.stringify(chat.steps).includes('base64')).toBe(false);
  expect(JSON.stringify(chat.steps).includes('U0hPVF9B')).toBe(false);
  expect(chat.steps.find((st: any) => st.tools.length).tools[0]).toEqual({ name: 'app_look', status: 'ok', ms: expect.any(Number) });
});

test('app_look: a summary never sends the pictures, and a look after a change is not a repeat of the look before it', async () => {
  const chat = appChat('look and fix');
  const requests = await withFetch([
    reply({ calls: [{ id: 'l1', name: 'app_look', args: '{}' }] }),
    reply({ calls: [{ id: 'w1', name: 'app_write', args: '{"path":"app.js","content":"x"}' }] }),
    reply({ calls: [{ id: 'l2', name: 'app_look', args: '{}' }] }),
    reply({ content: 'Done.' }),
  ], async () => { await runTurn(chat, env()); });
  expect(toolMsgs(chat, 'l2')[0].content.includes('exactly this result')).toBe(false);
  expect(toolMsgs(chat, 'l2')[0].content.includes('stopped')).toBe(false);
  // The compaction path of the chat (fold) reads the messages without private fields, so no picture goes to the summary.
  const serialized = X.serializeForSummary(chat.messages);
  expect(serialized.includes('base64')).toBe(false);
  expect(serialized.includes('image_url')).toBe(false);
  // Four replies, and one more: the write is followed by the app_verify nudge, as after any change.
  expect(requests.length).toBe(5);
});


test('app_look: a summary request (fold) carries no picture, even for a chat with screenshots in it', async () => {
  const chat: any = appChat('start');
  chat.messages = [];
  for (let i = 0; i < 20; i++) {
    chat.messages.push({ role: 'user', content: `request ${i} ${'u'.repeat(6000)}` });
    chat.messages.push({ role: 'assistant', content: `answer ${i} ${'a'.repeat(6000)}` });
  }
  chat.messages.splice(10, 0, { role: 'assistant', content: '', tool_calls: [lookCall('shot')] }, { role: 'tool', tool_call_id: 'shot', content: 'Screen 360x780.', _name: 'app_look', _images: [SHOT] });
  const requests = await withFetch([reply({ finish: 'stop' }), reply({ content: 'Summary of work.' })], async () => {
    await compact(chat, 'k', new AbortController().signal);
  });
  expect(requests.length).toBe(2);
  for (const r of requests) {
    const body = JSON.stringify(r);
    expect(body.includes('base64')).toBe(false);
    expect(body.includes('image_url')).toBe(false);
  }
  expect(chat.messages[0]._summary).toBe(true);
});
