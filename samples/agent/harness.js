// The agent loop, in plain JavaScript: send the chat, stream the answer, run the tool calls the model asks for
// (keeping a copy first of anything a file change takes away), feed the results back, and repeat until it answers without tools.
import { complete, ApiError } from './api.js?v=36';
import * as T from './tools.js?v=36';
import { EXEC, preview, clip, openFiles } from './fs-tools.js?v=36';
import { DEV_EXEC } from './develop-tools.js?v=36';
import { explain, markWeb } from './develop.js?v=36';
import { readWeb } from './hold.js?v=36';
import { createApp } from './new-app.js?v=36';
import { contextWindow, maxContext, effortFor } from './models.js?v=36';
import * as X from './context.js?v=36';
import { mayOpen, siteOf } from './web-access.js?v=36';
import { RepeatGuard } from './repeat-guard.js?v=36';
import { apiMessages } from './prompt.js?v=36';
import { MAX_TOKENS, toolDefs, usedTokens, prune, fold, noteUsage } from './compaction.js?v=36';

// Per-result character caps for tool output (default 14000 in clip). Listings are capped lower: they add up fast.
const CAP = { ls: 8000, grep: 8000, glob: 8000, app_files: 8000, app_grep: 8000, app_glob: 8000 };

const MAX_ROUNDS = 80;
/** The reading tools that need the user's files. */
const FILES = new Set(['places', 'ls', 'read', 'stat', 'grep', 'glob']);

async function runTool(chat, call, env) {
  const ws = chat.workspace || 'home';
  const def = T.find(call.function.name, ws);
  const rec = { role: 'tool', tool_call_id: call.id, content: '', _name: call.function.name, _args: {}, _status: 'ok' };
  if (!def) return Object.assign(rec, { content: `Unknown tool: ${call.function.name}`, _status: 'error' });
  try { rec._args = JSON.parse(call.function.arguments || '{}'); } catch (e) {
    return Object.assign(rec, { content: 'The arguments were not valid JSON (the reply may have been cut off at the length limit). Call the tool again; split a big file into several smaller writes.', _status: 'error' });
  }
  if (env.signal.aborted) return Object.assign(rec, { content: 'Cancelled by the user.', _status: 'denied' });
  let kept = null;
  try {
    if (ws === 'home' && (def.kind === 'write' || FILES.has(def.name))) await openFiles();
    // Nothing asks unless the user turned that on. The one exception is a change nothing could bring back.
    if (def.kind === 'write') kept = await env.outcome.files.before(def.name, rec._args);
    if (def.kind === 'write' && (env.askFirst() || !kept)) {
      const card = { id: call.id, tool: def.name, args: rec._args, preview: await preview(def.name, rec._args, !!kept) };
      env.attention('approval');
      if (!(await env.approve(card))) { await kept?.drop(); return Object.assign(rec, { content: 'The user denied this change. Do not retry it; ask what they want instead.', _status: 'denied' }); }
    }
    // Opening an address sends it out, so with asking on, one the user did not name themselves is asked for too.
    // An address that is not https goes on to the tool, which refuses it.
    if (env.askFirst() && def.name === 'web_fetch' && siteOf(rec._args.url) && !mayOpen(chat, rec._args.url)) {
      env.attention('approval');
      const said = await env.approveSite({ id: call.id, tool: def.name, args: rec._args, site: siteOf(rec._args.url) });
      if (!said) return Object.assign(rec, { content: 'The user did not allow opening this address. Do not retry it or put its contents in another address; go on without it or ask.', _status: 'denied' });
      if (said === 'chat') (chat.sites ||= []).push(siteOf(rec._args.url));
    }
    if (def.kind === 'build') {
      env.outcome.newApp = await createApp(rec._args);
      return Object.assign(rec, { content: `Created ${env.outcome.newApp.slug}. The user's request goes on in its own tab.` });
    }
    // Before the write, so it still counts when the page is closed in the middle of the turn.
    if (def.kind === 'stage' && readWeb(chat)) await markWeb(ws);
    if (def.kind === 'ask') {
      env.attention('approval');
      const r = await env.ask({ id: call.id, tool: def.name, args: rec._args });
      if (r === null) return Object.assign(rec, { content: 'The user skipped this.', _status: 'denied' });
      rec.content = r;
    } else rec.content = clip(String(await (ws === 'home' ? EXEC[def.name](rec._args) : DEV_EXEC[def.name](rec._args, ws, env.signal))), CAP[def.name]);
    if (def.name === 'web_fetch') chat.webRead = true;
    await kept?.done();
  } catch (e) {
    await kept?.drop();
    Object.assign(rec, { content: `Error: ${ws === 'home' && def.kind !== 'build' ? (e.message || e) : explain(e)}`, _status: 'error' });
  }
  return rec;
}

const AFTER_WORK_NUDGE = 'You returned no text after writes. If the user\'s request is not finished, call the next tools now. If it is finished, write one or two short sentences (minimum one). Do not return empty.';
const KEEP_WORKING_NUDGE = 'You only read or listed files and then returned empty. The user\'s request is not done. Call tools now and make the changes. Do not stop after listing files. Do not return empty.';
const VERIFY_NUDGE = 'You changed files since your last app_verify. Call app_verify now and fix every FAIL or NOT CLEAN finding before you finish. If it is clean, then answer in one or two short sentences.';
const LOOP_NUDGE = 'Your last reply was cut off because it repeated the same text over and over. Do not think it through again. Take the next concrete step now: call one tool. If a part of a file keeps failing, rewrite that whole part in a simpler way.';
const MAX_LOOPS = 2;
const MAX_BROKEN = 3;
const MAX_EMPTY_CONTINUES = 2;
const STUCK_SKIPPED = 'skipped: the turn was stopped because a tool kept returning the same result';
const continuePrompt = (finish) => (finish === 'length'
  ? 'Your last reply was cut off (max tokens) with no text and no tool calls. Continue from where you left off: call a tool or write the next output.'
  : 'The user\'s request is not finished. Call tools now and do the work. If you are done, write one or two short sentences (minimum one). Do not return empty.');

const pause = (ms, signal) => new Promise((resolve, reject) => {
  const stop = () => { clearTimeout(timer); reject(new ApiError('aborted', 'Stopped')); };
  const timer = setTimeout(() => { signal.removeEventListener('abort', stop); resolve(); }, ms);
  if (signal.aborted) stop(); else signal.addEventListener('abort', stop, { once: true });
});

/** A nudge the model sees but the chat view hides. */
const nudge = (chat, text) => chat.messages.push({ role: 'user', content: text, _nudge: true });

/** Runs one user turn to the end. Throws ApiError (kind "aborted" when the user stopped it). */
export async function runTurn(chat, env) {
  const ws = chat.workspace || 'home';
  const app = ws !== 'home';
  const repeats = new RepeatGuard();
  let overflowRetried = false;
  let emptyContinues = 0;
  let loops = 0;
  let broken = 0;
  let silentEmptyRetry = false;
  let toolsOk = false;
  let wroteOk = false;
  let afterWriteNudge = false;
  let keepWorkingNudge = false;
  let verifyNudge = false;
  let dirty = false; // an app file changed since the last app_verify
  let canVerify = true;
  let rounds = 0;
  // What run.js needs to decide whether the changes go live by themselves.
  const outcome = env.outcome || {};
  while (rounds < MAX_ROUNDS) {
    rounds++;
    prune(chat);
    const maxTokens = X.replyTokens(maxContext(chat.model), MAX_TOKENS);
    if (X.shouldCompact(usedTokens(chat), contextWindow(chat.model), maxTokens)) {
      env.compacting?.(true);
      try { await fold(chat, env.key, env.signal); } finally { env.compacting?.(false); }
      env.update();
    }
    const msg = { role: 'assistant', content: '', _reasoning: '' };
    chat.messages.push(msg);
    let res;
    try {
      res = await complete({
        key: env.key, model: chat.model, effort: effortFor(chat.model, chat.effort), signal: env.signal, tools: toolDefs(chat), maxTokens, fast: !!chat.fast, sessionId: chat.id,
        messages: apiMessages({ messages: chat.messages.slice(0, -1) }, chat.model, ws),
        on: (d) => { msg.content += d.text || ''; msg._reasoning += d.reasoning || ''; env.update(); },
      });
    } catch (e) {
      const overflow = e instanceof ApiError && e.kind === 'context';
      // The connection or the provider gave up in the middle of an answer: ask again before bothering the user.
      const again = e instanceof ApiError && e.partial && broken < MAX_BROKEN;
      const loop = e instanceof ApiError && e.kind === 'loop';
      if (!msg.content || overflow || loop || again) chat.messages.pop();
      // The repeated text goes, or the model would read it and carry on with it.
      if (loop && loops < MAX_LOOPS) { loops++; nudge(chat, LOOP_NUDGE); env.update(); continue; }
      if (again) { env.update(); await pause(1000 * 2 ** broken++, env.signal); rounds--; continue; }
      // The chat no longer fits: compact once and try the same request again.
      if (e instanceof ApiError && e.kind === 'context' && !overflowRetried) {
        overflowRetried = true;
        env.compacting?.(true);
        let ok = false;
        try { ok = await fold(chat, env.key, env.signal); } finally { env.compacting?.(false); }
        if (!ok) throw new ApiError('context', 'This chat no longer fits the model\'s context and could not be compacted. Start a new chat.');
        env.update();
        rounds--;
        continue;
      }
      throw e;
    }
    loops = 0;
    broken = 0;
    noteUsage(chat, res.usage);
    msg.content = res.content;
    const empty = !res.content.trim() && !res.toolCalls.length;
    if (empty) {
      // No text and no tool calls: the model gave up or stalled. Same recovery as the built-in agent.
      chat.messages.pop();
      env.update();
      const finish = res.finish;
      if (finish === 'tool_calls' && !silentEmptyRetry) { silentEmptyRetry = true; rounds--; continue; }
      if (finish !== 'length' && toolsOk && !wroteOk && !keepWorkingNudge) { keepWorkingNudge = true; nudge(chat, KEEP_WORKING_NUDGE); continue; }
      if (wroteOk && finish !== 'length') {
        if (!afterWriteNudge) { afterWriteNudge = true; nudge(chat, AFTER_WORK_NUDGE); continue; }
        return null;
      }
      if (emptyContinues < MAX_EMPTY_CONTINUES) { emptyContinues++; nudge(chat, continuePrompt(finish)); continue; }
      throw new ApiError('other', 'The model returned an empty reply twice (no text and no tool calls). Try again, or pick another model.');
    }
    silentEmptyRetry = false;
    if (res.toolCalls.length) msg.tool_calls = res.toolCalls;
    env.update();
    if (!res.toolCalls.length) {
      if (app && dirty && canVerify && !verifyNudge && res.finish !== 'length') { verifyNudge = true; nudge(chat, VERIFY_NUDGE); continue; }
      return res.finish === 'length' ? 'The answer was cut off by the model\'s length limit.' : null;
    }
    let stuck = null;
    for (const call of res.toolCalls) {
      if (stuck || outcome.newApp) {
        chat.messages.push({ role: 'tool', tool_call_id: call.id, content: stuck ? STUCK_SKIPPED : 'skipped: the turn ended because a new app was started', _name: call.function.name, _args: {}, _status: 'error' });
        continue;
      }
      const rec = await runTool(chat, call, env);
      if (rec._status === 'ok') {
        toolsOk = true;
        if (['app_write', 'app_edit', 'app_delete'].includes(rec._name)) { wroteOk = true; dirty = true; outcome.wrote = true; outcome.problem = 'The last changes were not checked.'; }
        if (rec._name === 'app_verify') { dirty = false; if (rec.content.startsWith('NOT VERIFIED')) canVerify = false; outcome.checked = true; outcome.problem = /^(FAIL|NOT CLEAN)/.test(rec.content) ? 'The checks found errors.' : ''; }
      }
      if (rec._status === 'ok' && def(call, ws)?.kind !== 'ask') {
        const v = repeats.check(rec._name, call.function.arguments, rec.content);
        if (v.note) rec.content += `\n\n${v.note}`;
        if (v.stop) { stuck = v.stop; rec.content += `\n\nnote: the turn stopped here because ${rec._name} kept returning this same result.`; }
      }
      chat.messages.push(rec);
      env.update();
    }
    if (outcome.newApp) {
      chat.messages.push({ role: 'assistant', content: `Building ${outcome.newApp.name} in its own tab.` });
      env.update();
      return null;
    }
    if (stuck) {
      outcome.problem = 'The agent got stuck.';
      chat.messages.push({ role: 'assistant', content: stuck });
      env.update();
      return null;
    }
    if (env.signal.aborted) throw new ApiError('aborted', 'Stopped');
  }
  return `Stopped after ${MAX_ROUNDS} steps. Say "continue" to go on.`;
}

const def = (call, ws) => T.find(call.function.name, ws);

/** Summarises the older part of the chat into one checkpoint now (the user's Compact button). */
export async function compact(chat, key, signal) {
  prune(chat);
  if (!(await fold(chat, key, signal))) throw new Error('This chat is still short; there is nothing to compact.');
}

/** How full the context is, as a percentage of the model's window. */
export const contextPercent = (chat) => Math.min(100, Math.round((usedTokens(chat) / contextWindow(chat.model)) * 100));
