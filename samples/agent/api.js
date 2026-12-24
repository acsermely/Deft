// OpenRouter chat completions over plain fetch: SSE streaming, tool-call accumulation, retries with backoff on
// 429 and 5xx, and errors that say what to do. The key is only ever put in the Authorization header.
import { LoopGuard } from './loop.js?v=38';

const URL_CHAT = 'https://openrouter.ai/api/v1/chat/completions';
// Up to this many tries for a refusal that is worth another try, or a connection that failed before any text came.
const RETRIES = 10;
const RETRY_STATUS = new Set([408, 409, 425, 429]);
// Nothing at all for this long, not even OpenRouter's keep-alive lines: the connection is dead although it looks open.
const SILENT_MS = 180000;
// The reply lengths tried in turn when a provider refuses one: a step is only taken to a length below the one refused.
// The length that worked is kept for the model for the session.
const LIMIT_STEPS = [65536, 16384, 8192];
// Retry-After up to this long is waited; a longer one ends the request with a message that says how long.
const RETRY_AFTER_MAX_MS = 60000;
// The smallest reply worth asking for when the account can only pay for part of it.
const MIN_AFFORD = 4096;
const limitOf = new Map(); // model id -> the lower reply length it took

/** An error with a `kind` the UI can act on: nokey, badkey, credits, rate, context, limit, server, network, loop, aborted, other. */
export class ApiError extends Error {
  constructor(kind, message, partial = false) {
    super(message);
    this.kind = kind;
    this.partial = partial; // broke off while the answer came in, so the same request can be sent again
  }
}

/** 2 s, doubling, at most 10 s. */
const backoff = (attempt) => Math.min(2000 * 2 ** attempt, 10000);

const sleep = (ms, signal) => new Promise((resolve, reject) => {
  const t = setTimeout(resolve, ms);
  signal?.addEventListener('abort', () => { clearTimeout(t); reject(new ApiError('aborted', 'Stopped')); }, { once: true });
});

// Messages about the reply length (max_tokens and its kin). Some also say "maximum output tokens", which is not a context problem.
const LIMIT = /max_tokens|max_completion_tokens|output (length|tokens)|maximum output|no endpoints found/i;
const CONTEXT = /context|too long|prompt is too|token limit/i;

async function failure(res) {
  let msg = '';
  try { msg = (await res.json())?.error?.message || ''; } catch (e) { /* not JSON: the status says enough */ }
  if (res.status === 401 || res.status === 403) return new ApiError('badkey', 'OpenRouter did not accept the key. Sign in again or paste a new key in Settings.');
  if (res.status === 402) {
    // When the reply length is what the account cannot pay for, OpenRouter names the number of tokens it can afford.
    const afford = Number((msg.match(/afford\D{0,12}(\d+)/i) || [])[1]) || 0;
    return Object.assign(new ApiError('credits', 'Your OpenRouter account is out of credits. Add credit on openrouter.ai, or use the free models.'), { afford });
  }
  if (res.status === 429) return new ApiError('rate', 'OpenRouter is rate limiting this model. Wait a moment and try again, or pick another model.');
  const isLimit = LIMIT.test(msg);
  if (res.status === 413 || CONTEXT.test(msg) || (/maximum.*tokens/i.test(msg) && !isLimit)) return new ApiError('context', 'This chat no longer fits the model\'s context. Use Compact in the context sheet, or start a new chat.');
  // "No endpoints found" has other causes too (privacy settings, a model without tools), so OpenRouter's own words are shown.
  if ((res.status === 400 || res.status === 404) && isLimit) return new ApiError('limit', `OpenRouter has no provider for this request: ${msg.slice(0, 300)}`);
  if (res.status >= 500) return new ApiError('server', `OpenRouter had a problem (HTTP ${res.status}). Try again.`);
  return new ApiError('other', msg || `OpenRouter refused the request (HTTP ${res.status}).`);
}

/**
 * Whether the key's account can only use free models: it never bought credit. False when OpenRouter does not say in time;
 * a paid model then fails with "credits", and that notice offers the free one.
 */
export async function onlyFree(key) {
  try {
    const res = await fetch('https://openrouter.ai/api/v1/key', { headers: { authorization: `Bearer ${key}` }, signal: AbortSignal.timeout(8000) });
    return res.ok && (await res.json())?.data?.is_free_tier === true;
  } catch (e) { return false; }
}

/** Reads an SSE body and calls onChunk with every parsed JSON event, and alive() with every sign of life. */
async function readSse(res, onChunk, signal, alive) {
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buf = '';
  signal?.addEventListener('abort', () => reader.cancel().catch(() => undefined), { once: true });
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      alive();
      buf += decoder.decode(value, { stream: true });
      let nl;
      while ((nl = buf.indexOf('\n')) >= 0) {
        const line = buf.slice(0, nl).replace(/\r$/, '');
        buf = buf.slice(nl + 1);
        if (!line.startsWith('data:')) continue; // blank lines and ": OPENROUTER PROCESSING" comments
        const data = line.slice(5).trim();
        if (data === '[DONE]') return;
        try { onChunk(JSON.parse(data)); } catch (e) { if (e instanceof ApiError) throw e; /* a torn line: skip it */ }
      }
    }
  } finally { reader.cancel().catch(() => undefined); } // left early: the model must not go on writing, and costing money
}

/**
 * One streamed completion. `on` gets { text, reasoning } deltas. Resolves { content, reasoning, reasoningDetails, toolCalls, usage, finish }.
 * Retries only before the first byte of the answer arrived. `trace`, when given, is filled in for the request log: the reply
 * length really sent, the retries, the provider and generation id OpenRouter reported, and the time to the first piece.
 */
export async function complete({ key, model, messages, tools, effort, signal, on, maxTokens, sessionId, fast, noTools, trace }) {
  if (!key) throw new ApiError('nokey', 'Sign in first: there is no OpenRouter key yet.');
  const t0 = Date.now();
  // OpenRouter keeps a session on the provider that served it, so fast mode needs a session of its own to change anything.
  const session = sessionId ? `${String(sessionId).slice(0, 240)}${fast ? '-fast' : ''}` : '';
  const body = { model, messages, stream: true, stream_options: { include_usage: true }, usage: { include: true } };
  if (tools?.length) {
    // Sorted by name with a cache breakpoint on the last one, so the tool block is a stable cacheable prefix.
    body.tools = [...tools].sort((a, b) => a.function.name.localeCompare(b.function.name));
    body.tools[body.tools.length - 1] = { ...body.tools.at(-1), cache_control: { type: 'ephemeral' } };
    if (noTools) body.tool_choice = 'none';
  }
  // Claude caches the conversation only when asked to (other makers do it by themselves). At the top level the breakpoint
  // moves along with the chat, so each round reads what the round before wrote instead of paying for all of it again.
  if (/^~?anthropic\//.test(model)) body.cache_control = { type: 'ephemeral' };
  if (effort) body.reasoning = { effort };
  // The reply length: what the caller asks for, or the lower one this model already refused a higher one for.
  const cap = maxTokens && Math.min(maxTokens, limitOf.get(model) || maxTokens);
  let stepped = false;
  if (cap) body.max_tokens = cap;
  if (session) body.session_id = session;
  // One model has many providers, and the fastest can cost ten times the cheapest, so speed is the user's choice (fast
  // mode). Either way OpenRouter still passes over providers that are unreliable or break tool calls.
  body.provider = { sort: fast ? 'throughput' : 'price' };
  let affordTried = false;
  // What the request log records (context.js stepOf): the reply length and the retry count of each try, as they were sent.
  const mark = (c) => {
    if (!trace) return;
    if (trace.firstMs === undefined) trace.firstMs = Date.now() - t0;
    if (c.id && trace.id === undefined) trace.id = c.id;
    if (c.provider && trace.provider === undefined) trace.provider = c.provider;
  };
  for (let attempt = 0; ; attempt++) {
    let res;
    if (trace) { trace.maxTokens = body.max_tokens; trace.retries = attempt; }
    const line = new AbortController();
    const hangUp = () => line.abort();
    signal?.addEventListener('abort', hangUp, { once: true });
    if (signal?.aborted) hangUp();
    let timer = 0;
    const alive = () => { clearTimeout(timer); timer = setTimeout(hangUp, SILENT_MS); };
    const done = () => { clearTimeout(timer); signal?.removeEventListener('abort', hangUp); };
    alive();
    try {
      res = await fetch(URL_CHAT, {
        method: 'POST',
        signal: line.signal,
        headers: { authorization: `Bearer ${key}`, 'content-type': 'application/json', 'x-title': 'Barebone Agent', ...(session ? { 'x-session-id': session } : {}) },
        body: JSON.stringify(body),
      });
    } catch (e) {
      done();
      if (signal?.aborted) throw new ApiError('aborted', 'Stopped');
      if (attempt < RETRIES) { await sleep(backoff(attempt), signal); continue; }
      throw new ApiError('network', 'Could not reach OpenRouter. Check the connection and try again.');
    }
    if (!res.ok) {
      const err = await failure(res);
      done();
      // Refused before any text came: the same request goes again at the next length down.
      const next = err.kind === 'limit' ? LIMIT_STEPS.find((s) => s < body.max_tokens) : undefined;
      if (next) { stepped = true; body.max_tokens = next; continue; }
      // The account can pay for part of the reply: ask for that much, once.
      if (err.kind === 'credits' && err.afford >= MIN_AFFORD && !affordTried && body.max_tokens > err.afford) {
        affordTried = true;
        body.max_tokens = err.afford;
        continue;
      }
      const retryable = RETRY_STATUS.has(res.status) || err.kind === 'server';
      if (retryable && attempt < RETRIES) {
        const after = Number(res.headers.get('retry-after')) * 1000;
        if (after > RETRY_AFTER_MAX_MS) throw new ApiError('rate', `OpenRouter asks to wait ${Math.ceil(after / 1000)} seconds before the next try, which is longer than a minute. Try again later, or pick another model.`);
        await sleep(after || backoff(attempt), signal);
        continue;
      }
      throw err;
    }
    if (stepped) limitOf.set(model, body.max_tokens);
    try { return await collect(res, on, signal, alive, mark); } finally { done(); }
  }
}

/** Adds one streamed reasoning detail: text is joined per index; signatures and encrypted data are kept as sent. */
function mergeDetail(list, x) {
  if (!x || typeof x !== 'object') return;
  const y = x.index === undefined ? undefined : list.find((d) => d.index === x.index);
  if (!y) { list.push({ ...x }); return; }
  for (const [k, v] of Object.entries(x)) {
    if (v === undefined || v === null) continue;
    y[k] = (k === 'text' || k === 'summary') && typeof y[k] === 'string' && typeof v === 'string' ? y[k] + v : v;
  }
}

async function collect(res, on, signal, alive, mark) {
  const out = { content: '', reasoning: '', reasoningDetails: [], toolCalls: [], usage: null, finish: null };
  const said = new LoopGuard(false);
  const thought = new LoopGuard(true);
  const check = (guard, piece) => { if (guard.add(piece)) throw new ApiError('loop', 'The model kept repeating itself. Try again, or pick another model.'); };
  try {
    await readSse(res, (c) => {
      mark?.(c);
      if (c.error) throw new ApiError(/context/i.test(c.error.message || '') ? 'context' : 'other', c.error.message || 'The model stopped with an error.', !/context/i.test(c.error.message || ''));
      if (c.usage) out.usage = c.usage;
      const choice = c.choices?.[0];
      if (!choice) return;
      const d = choice.delta || {};
      if (d.content) { out.content += d.content; on?.({ text: d.content }); check(said, d.content); }
      const r = d.reasoning || d.reasoning_content;
      if (r) { out.reasoning += r; on?.({ reasoning: r }); check(thought, r); }
      for (const x of d.reasoning_details || []) mergeDetail(out.reasoningDetails, x);
      for (const t of d.tool_calls || []) {
        const slot = (out.toolCalls[t.index ?? 0] ||= { id: '', type: 'function', function: { name: '', arguments: '' } });
        if (t.id) slot.id = t.id;
        if (t.function?.name) slot.function.name += t.function.name;
        if (t.function?.arguments) slot.function.arguments += t.function.arguments;
      }
      if (choice.finish_reason) out.finish = choice.finish_reason;
    }, signal, alive);
    // Stop can end the stream like a finished answer does; the half reply must not count as a finished turn.
    if (signal?.aborted) throw new ApiError('aborted', 'Stopped');
  } catch (e) {
    if (signal?.aborted) throw new ApiError('aborted', 'Stopped');
    if (e instanceof ApiError) throw e;
    throw new ApiError('network', 'The connection dropped while the answer was streaming. Try again.', true);
  }
  out.toolCalls = out.toolCalls.filter(Boolean).map((t, i) => ({ ...t, id: t.id || `call_${Date.now()}_${i}` }));
  return out;
}
