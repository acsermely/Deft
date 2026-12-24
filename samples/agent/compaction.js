// Keeping the chat inside the model's window: how full the prompt is, how long a reply may be, and folding the older part
// of the chat into one checkpoint when the prompt passes the user's share (automatically, after an overflow, or on the
// user's Compact). Old tool results are never shortened before a fold: the summary is the only thing that shrinks a chat.
import { complete, ApiError } from './api.js?v=37';
import * as T from './tools.js?v=37';
import { contextWindow, maxContext, effortFor, lowestEffort, replyLimit } from './models.js?v=37';
import * as X from './context.js?v=37';
import { systemPrompt } from './prompt.js?v=37';

/** Keeps what the provider counted for the prompt and the reply it wrote, and for which model: the next request carries both again. */
export function noteUsage(chat, usage) {
  if (!usage) return;
  chat.contextTokens = (usage.prompt_tokens || 0) + (usage.completion_tokens || 0) || chat.contextTokens || 0;
  chat.contextAt = chat.messages.length; // the messages up to here are in that count
  chat.contextModel = chat.model; // a count is only the next request's size for the model that made it
  chat.cost = (chat.cost || 0) + (usage.cost || 0);
}

/** After an empty reply was dropped from the chat: its thinking is not sent again, so only the prompt counts. */
export function noteDropped(chat, usage) {
  if (!usage?.prompt_tokens) return;
  chat.contextTokens = usage.prompt_tokens;
  chat.contextAt = chat.messages.length;
  chat.contextModel = chat.model;
}

/** The tool definitions this chat's workspace sends. */
export const toolDefs = (chat) => T.forApi(chat.workspace);

/**
 * What the next request holds: what the provider counted for the last one (`measured`), and the estimate of what was
 * added since (`estimated`). Without a count, or when the model has changed since it was made (its reasoning and tokens
 * are not the same), everything is estimated.
 */
export function promptTokens(chat) {
  const ws = chat.workspace || 'home';
  const model = chat.model;
  if (chat.contextTokens && chat.contextAt <= chat.messages.length && chat.contextModel === model) {
    return { measured: chat.contextTokens, estimated: X.estimateRequest(chat.messages.slice(chat.contextAt), [], '', model) };
  }
  return { measured: 0, estimated: X.estimateRequest(chat.messages, toolDefs(chat), systemPrompt(ws), model) };
}

/** Tokens the next request uses. */
export const usedTokens = (chat) => { const p = promptTokens(chat); return p.measured + p.estimated; };

/** The output limit for the next request of this chat: the model's reply limit, fitted to the room left. */
export const outputBudget = (chat, limit) => X.outputLimit(limit, maxContext(chat.model), promptTokens(chat));

const plain = (m) => {
  const o = {};
  for (const [k, v] of Object.entries(m)) if (!k.startsWith('_')) o[k] = v;
  if (Array.isArray(o.content)) o.content = o.content.map((p) => (p.type === 'image_url' ? '[image]' : p.text)).join('\n');
  return o;
};

/**
 * Folds everything before the recent tail (up to KEEP_RECENT_TOKENS, less on a small window) into one checkpoint. False
 * when there is nothing to fold or no summary came back. The summary may be as long as any reply of the model (or the room
 * left), with the lowest reasoning effort; when it comes back empty or cut off, it is asked once more as a text transcript.
 */
export async function fold(chat, key, signal) {
  const msgs = chat.messages;
  const window = contextWindow(chat.model);
  const tailAt = X.repairTailStart(msgs, X.tailStart(msgs, X.keepRecentFor(window), chat.model));
  if (tailAt <= 0) return false;
  const head = msgs.slice(0, tailAt);
  const tail = msgs.slice(tailAt);
  const sys = { role: 'system', content: systemPrompt(chat.workspace || 'home') };
  const tools = toolDefs(chat);
  const real = maxContext(chat.model);
  const requested = await replyLimit(chat.model);
  const live = [sys, ...head.map(plain), { role: 'user', content: X.COMPACT_PROMPT }];
  const transcript = [sys, { role: 'user', content: `${X.serializeForSummary(head)}\n\n${X.COMPACT_PROMPT}` }];
  // The copies in `live` have no `_` fields, so no reasoning goes to the summary either way.
  const liveEst = X.estimateRequest(live, tools, '', chat.model);
  const transcriptEst = X.estimateRequest(transcript, [], '', chat.model);
  // The message form first when it fits with room for the summary; the transcript is the fallback.
  const attempts = [];
  if (liveEst * 1.15 + 1024 <= real) {
    attempts.push({ messages: live, tools, sessionId: chat.id, est: liveEst });
  }
  attempts.push({ messages: transcript, tools: undefined, sessionId: `${chat.id}-compact`, est: transcriptEst });
  let summary = '';
  for (const a of attempts) {
    const effort = lowestEffort(chat.model) || effortFor(chat.model, chat.effort);
    const maxTokens = X.outputLimit(requested, real, { measured: 0, estimated: a.est });
    const trace = {};
    const at = Date.now();
    try {
      const res = await complete({
        key, model: chat.model, effort, signal, messages: a.messages,
        tools: a.tools, noTools: true, maxTokens, fast: !!chat.fast, sessionId: a.sessionId, trace,
      });
      X.logStep(chat, X.stepOf({ kind: 'summary', model: chat.model, effort, at, trace, res, key }));
      summary = (res.content || '').trim();
      if (summary) break;
    } catch (e) {
      X.logStep(chat, X.stepOf({ kind: 'summary', model: chat.model, effort, at, trace, err: e, key }));
      if (e instanceof ApiError && e.kind === 'aborted') throw e;
    }
  }
  if (!summary) return false;
  // Always a user message (the built-in agent flips to assistant before a user tail): a chat must not start with an
  // assistant message for every provider, and neighbouring user messages are merged by the API.
  chat.messages = [{ role: 'user', content: X.wrapCheckpoint(summary, X.docsRead(head)), _summary: true }, ...tail];
  chat.contextTokens = 0;
  chat.contextAt = 0;
  chat.contextModel = null; // the count was of messages that are gone now
  return true;
}

/** Summarises the older part of the chat into one checkpoint now (the user's Compact button). */
export async function compact(chat, key, signal) {
  if (!(await fold(chat, key, signal))) throw new Error('This chat is still short; there is nothing to compact.');
}

/** How full the context is, as a percentage of the user's window. */
export const contextPercent = (chat) => Math.min(100, Math.round((usedTokens(chat) / contextWindow(chat.model)) * 100));
