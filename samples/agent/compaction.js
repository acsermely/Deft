// Keeping the chat inside the model's window: how full it is, pruning old tool output, and folding the older part of
// the chat into one checkpoint (automatically at 80%, after an overflow, or on the user's Compact).
import { complete, ApiError } from './api.js?v=35';
import * as T from './tools.js?v=35';
import { contextWindow, maxContext, effortFor } from './models.js?v=35';
import * as X from './context.js?v=35';
import { systemPrompt } from './prompt.js?v=35';

// The longest reply to ask for.
export const MAX_TOKENS = 16384;

export function noteUsage(chat, usage) {
  if (!usage) return;
  chat.contextTokens = usage.prompt_tokens || chat.contextTokens || 0;
  chat.cost = (chat.cost || 0) + (usage.cost || 0);
}


/** The tool definitions this chat's workspace sends. */
export const toolDefs = (chat) => T.forApi(chat.workspace);

/** Tokens the next request uses: the larger of the provider's last prompt count and the local estimate. */
export function usedTokens(chat) {
  const ws = chat.workspace || 'home';
  if (!chat.messages.length) return 0;
  const sys = systemPrompt(ws);
  return Math.max(X.estimateRequest(chat.messages, toolDefs(chat), sys), chat.contextTokens || 0);
}

/** Old tool bodies become stubs by token budget; the provider's last count is lowered by what went. */
export function prune(chat) {
  const cleared = X.pruneToolBodies(chat.messages, X.pruneKeepTokens(contextWindow(chat.model)));
  if (cleared > 0 && chat.contextTokens) chat.contextTokens = Math.max(0, chat.contextTokens - cleared);
}

const plain = (m) => {
  const o = {};
  for (const [k, v] of Object.entries(m)) if (!k.startsWith('_')) o[k] = v;
  if (Array.isArray(o.content)) o.content = o.content.map((p) => (p.type === 'image_url' ? '[image]' : p.text)).join('\n');
  return o;
};

/**
 * Folds everything before the recent tail (about KEEP_RECENT_TOKENS) into one checkpoint. False when there is
 * nothing to fold or the summary failed. The summary request is real messages when they fit, else a text transcript.
 */
export async function fold(chat, key, signal) {
  X.pruneToolBodies(chat.messages);
  const msgs = chat.messages;
  const tailAt = X.repairTailStart(msgs, X.tailStart(msgs, X.KEEP_RECENT_TOKENS));
  if (tailAt <= 0) return false;
  const head = msgs.slice(0, tailAt);
  const tail = msgs.slice(tailAt);
  const sys = { role: 'system', content: systemPrompt(chat.workspace || 'home') };
  const maxTokens = X.replyTokens(maxContext(chat.model), X.SUMMARY_MAX_TOKENS);
  const tools = toolDefs(chat);
  const live = [sys, ...head.map(plain), { role: 'user', content: X.COMPACT_PROMPT }];
  // Against what the model takes, not the user's limit: a chat over a limit that was just lowered still folds whole.
  const fallback = X.overBudget(X.estimateRequest(head, tools, sys.content) + 400, maxContext(chat.model), maxTokens);
  const messages = fallback ? [sys, { role: 'user', content: `${X.serializeForSummary(head)}\n\n${X.COMPACT_PROMPT}` }] : live;
  let res;
  try {
    res = await complete({ key, model: chat.model, effort: effortFor(chat.model, chat.effort), signal, messages, tools: fallback ? undefined : tools, noTools: true, maxTokens, fast: !!chat.fast, sessionId: fallback ? `${chat.id}-compact` : chat.id });
  } catch (e) {
    if (e instanceof ApiError && e.kind === 'aborted') throw e;
    return false;
  }
  const summary = (res.content || '').trim();
  if (!summary) return false;
  // Always a user message (the built-in agent flips to assistant before a user tail): a chat must not start with an
  // assistant message for every provider, and neighbouring user messages are merged by the API.
  chat.messages = [{ role: 'user', content: X.wrapCheckpoint(summary, X.docsRead(head)), _summary: true }, ...tail];
  chat.contextTokens = 0;
  return true;
}

/** Summarises the older part of the chat into one checkpoint now (the user's Compact button). */
export async function compact(chat, key, signal) {
  prune(chat);
  if (!(await fold(chat, key, signal))) throw new Error('This chat is still short; there is nothing to compact.');
}

/** How full the context is, as a percentage of the model's window. */
export const contextPercent = (chat) => Math.min(100, Math.round((usedTokens(chat) / contextWindow(chat.model)) * 100));
