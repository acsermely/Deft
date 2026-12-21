// OpenRouter chat completions over plain fetch: SSE streaming, tool-call accumulation, retries with backoff on
// 429 and 5xx, and errors that say what to do. The key is only ever put in the Authorization header.
const URL_CHAT = 'https://openrouter.ai/api/v1/chat/completions';
const RETRIES = 3;

/** An error with a `kind` the UI can act on: nokey, badkey, credits, rate, context, server, network, aborted, other. */
export class ApiError extends Error {
  constructor(kind, message) {
    super(message);
    this.kind = kind;
  }
}

const sleep = (ms, signal) => new Promise((resolve, reject) => {
  const t = setTimeout(resolve, ms);
  signal?.addEventListener('abort', () => { clearTimeout(t); reject(new ApiError('aborted', 'Stopped')); }, { once: true });
});

async function failure(res) {
  let msg = '';
  try { msg = (await res.json())?.error?.message || ''; } catch (e) { /* not JSON: the status says enough */ }
  if (res.status === 401 || res.status === 403) return new ApiError('badkey', 'OpenRouter did not accept the key. Sign in again or paste a new key in Settings.');
  if (res.status === 402) return new ApiError('credits', 'Your OpenRouter account is out of credits. Add credit on openrouter.ai, or pick the free model.');
  if (res.status === 429) return new ApiError('rate', 'OpenRouter is rate limiting this model. Wait a moment and try again, or pick another model.');
  if (res.status === 413 || /context|too long|maximum.*tokens|token limit|prompt is too/i.test(msg)) return new ApiError('context', 'This chat no longer fits the model\'s context. Use Compact in the context sheet, or start a new chat.');
  if (res.status >= 500) return new ApiError('server', `OpenRouter had a problem (HTTP ${res.status}). Try again.`);
  return new ApiError('other', msg || `OpenRouter refused the request (HTTP ${res.status}).`);
}

/** Reads an SSE body and calls onChunk with every parsed JSON event. */
async function readSse(res, onChunk, signal) {
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buf = '';
  signal?.addEventListener('abort', () => reader.cancel().catch(() => undefined), { once: true });
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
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
}

/**
 * One streamed completion. `on` gets { text, reasoning } deltas. Resolves { content, reasoning, toolCalls, usage, finish }.
 * Retries only before the first byte of the answer arrived.
 */
export async function complete({ key, model, messages, tools, effort, signal, on, maxTokens, sessionId, fast, noTools }) {
  if (!key) throw new ApiError('nokey', 'Sign in first: there is no OpenRouter key yet.');
  const body = { model, messages, stream: true, stream_options: { include_usage: true }, usage: { include: true } };
  if (tools?.length) {
    // Sorted by name with a cache breakpoint on the last one, so the tool block is a stable cacheable prefix.
    body.tools = [...tools].sort((a, b) => a.function.name.localeCompare(b.function.name));
    body.tools[body.tools.length - 1] = { ...body.tools.at(-1), cache_control: { type: 'ephemeral' } };
    if (noTools) body.tool_choice = 'none';
  }
  if (effort) body.reasoning = { effort };
  if (maxTokens) body.max_tokens = maxTokens;
  if (sessionId) body.session_id = String(sessionId).slice(0, 256);
  if (fast) body.provider = { sort: 'throughput' };
  for (let attempt = 0; ; attempt++) {
    let res;
    try {
      res = await fetch(URL_CHAT, {
        method: 'POST',
        signal,
        headers: { authorization: `Bearer ${key}`, 'content-type': 'application/json', 'x-title': 'Barebone Agent', ...(sessionId ? { 'x-session-id': String(sessionId).slice(0, 256) } : {}) },
        body: JSON.stringify(body),
      });
    } catch (e) {
      if (signal?.aborted) throw new ApiError('aborted', 'Stopped');
      if (attempt < RETRIES) { await sleep(1000 * 2 ** attempt, signal); continue; }
      throw new ApiError('network', 'Could not reach OpenRouter. Check the connection and try again.');
    }
    if (!res.ok) {
      const err = await failure(res);
      const retryable = err.kind === 'rate' || err.kind === 'server';
      if (retryable && attempt < RETRIES) {
        const wait = Number(res.headers.get('retry-after')) * 1000 || 1000 * 2 ** attempt + Math.random() * 300;
        await sleep(Math.min(wait, 20000), signal);
        continue;
      }
      throw err;
    }
    return collect(res, on, signal);
  }
}

async function collect(res, on, signal) {
  const out = { content: '', reasoning: '', toolCalls: [], usage: null, finish: null };
  try {
    await readSse(res, (c) => {
      if (c.error) throw new ApiError(/context/i.test(c.error.message || '') ? 'context' : 'other', c.error.message || 'The model stopped with an error.');
      if (c.usage) out.usage = c.usage;
      const choice = c.choices?.[0];
      if (!choice) return;
      const d = choice.delta || {};
      if (d.content) { out.content += d.content; on?.({ text: d.content }); }
      const r = d.reasoning || d.reasoning_content;
      if (r) { out.reasoning += r; on?.({ reasoning: r }); }
      for (const t of d.tool_calls || []) {
        const slot = (out.toolCalls[t.index ?? 0] ||= { id: '', type: 'function', function: { name: '', arguments: '' } });
        if (t.id) slot.id = t.id;
        if (t.function?.name) slot.function.name += t.function.name;
        if (t.function?.arguments) slot.function.arguments += t.function.arguments;
      }
      if (choice.finish_reason) out.finish = choice.finish_reason;
    }, signal);
  } catch (e) {
    if (signal?.aborted) throw new ApiError('aborted', 'Stopped');
    if (e instanceof ApiError) throw e;
    throw new ApiError('network', 'The connection dropped while the answer was streaming. Try again.');
  }
  out.toolCalls = out.toolCalls.filter(Boolean).map((t, i) => ({ ...t, id: t.id || `call_${Date.now()}_${i}` }));
  return out;
}
