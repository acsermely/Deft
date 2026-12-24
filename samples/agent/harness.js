// The agent loop, in plain JavaScript: send the chat, stream the answer, run the tool calls the model asks for
// (keeping a copy first of anything a file change takes away), feed the results back, and repeat until it answers without tools.
import { complete, ApiError } from './api.js?v=38';
import * as T from './tools.js?v=38';
import { EXEC, preview, clip, openFiles } from './fs-tools.js?v=38';
import { DEV_EXEC } from './develop-tools.js?v=38';
import { explain, markWeb } from './develop.js?v=38';
import { readWeb } from './hold.js?v=38';
import { createApp } from './new-app.js?v=38';
import { contextWindow, effortFor, lowestEffort, replyLimit, hasVision } from './models.js?v=38';
import { pictureLine } from './look-steps.js?v=38';
import * as X from './context.js?v=38';
import { mayOpen, siteOf } from './web-access.js?v=38';
import { RepeatGuard } from './repeat-guard.js?v=38';
import { READ_OUT } from './read-page.js?v=38';
import { apiMessages } from './prompt.js?v=38';
import { toolDefs, usedTokens, fold, noteUsage, noteDropped, outputBudget } from './compaction.js?v=38';

// One limit for every tool result, as OpenCode has: a result is cut at this many characters, with room for the note
// that says where to go on. Every tool's own cut stays below it.
const TOOL_LIMIT = READ_OUT + 4000;
// Empty or cut-off replies in a row that end the turn (OpenCode gives up at the third).
const MAX_RUN = 3;
// Rounds in a row in which every tool call failed. There is no step cap, so this ends a turn that only makes errors.
const MAX_FAILED = 10;
/** The reading tools that need the user's files. */
const FILES = new Set(['places', 'ls', 'read', 'stat', 'grep', 'glob']);

// Providers can refuse a history that holds broken JSON, so the stored call gets empty arguments instead.
const badArgs = (call) => { try { const a = JSON.parse(call.function.arguments || '{}'); return typeof a !== 'object' || a === null; } catch (e) { return true; } };

async function runTool(chat, call, env, finish) {
  const ws = chat.workspace || 'home';
  const def = T.find(call.function.name, ws);
  const rec = { role: 'tool', tool_call_id: call.id, content: '', _name: call.function.name, _args: {}, _status: 'ok' };
  if (badArgs(call)) {
    call.function.arguments = '{}';
    return Object.assign(rec, { content: `Nothing was saved: this call's arguments were cut off${finish === 'length' ? ' at the reply length limit' : ' (they were not valid JSON)'}. Write smaller files: split the code into several modules of at most about 300 lines, and write them one per call. Then call the tool again.`, _status: 'error' });
  }
  rec._args = JSON.parse(call.function.arguments || '{}');
  if (!def) return Object.assign(rec, { content: `Unknown tool: ${call.function.name}`, _status: 'error' });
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
    } else {
      const got = await (ws === 'home' ? EXEC[def.name](rec._args) : DEV_EXEC[def.name](rec._args, ws, env.signal));
      // A tool that shows a picture returns { text, shot }: the picture goes to the model only when it can see, and the
      // picture is kept on the result (not in its text, which the repeat guard compares), so the chat can show it too.
      if (got && typeof got === 'object') {
        const vision = hasVision(chat.model);
        rec.content = clip(`${got.text}\n${pictureLine(got, vision)}`, TOOL_LIMIT);
        if (got.shot && vision) rec._images = [got.shot];
      } else rec.content = clip(String(got), TOOL_LIMIT);
    }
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
const STUCK_SKIPPED = 'skipped: the turn was stopped because a tool kept returning the same result';
// A reply with no text and no tool call: most often the model spent its whole reply on thinking. The end of that thinking
// goes along, so the plan is not lost.
const RECOVER_NUDGE = 'Your last reply had no text and no tool call: it ended in thinking. Stop planning. Call one tool now, and start with one small file.';
const thinkingTail = (res) => {
  const lost = (res.reasoning || '').slice(-3000);
  return lost ? `\n\nThe end of the thinking you lost:\n${lost}` : '';
};
const recoverNudge = (res) => `${RECOVER_NUDGE}${thinkingTail(res)}`;
const CUT_TEXT_NUDGE = 'Your last reply was cut off by the length limit before you made any change. Do not think it through again. Call the next tool now and start with one small file.';
const ANNOUNCE_NUDGE = 'You only said what you are about to do, and nothing has been changed yet. Do it now: call the tool that makes the change. Do not describe it again.';
// Text that only announces the next step ("Now I'll write the game", "Let me create the files:"). A question or an answer is not one.
const ANNOUNCE = /\b(let me|let's|i'll|i will|i'm going to|i am going to|now i|next i)\b[^.!?\n]{0,80}\b(write|create|build|make|add|set up|start|update|edit|generate|implement|code)\b/i;
const announces = (text) => {
  const t = text.trim();
  if (!t || t.endsWith('?')) return false;
  return t.endsWith(':') || (t.length < 600 && ANNOUNCE.test(t));
};

const pause = (ms, signal) => new Promise((resolve, reject) => {
  const stop = () => { clearTimeout(timer); reject(new ApiError('aborted', 'Stopped')); };
  const timer = setTimeout(() => { signal.removeEventListener('abort', stop); resolve(); }, ms);
  if (signal.aborted) stop(); else signal.addEventListener('abort', stop, { once: true });
});

/** A nudge the model sees but the chat view hides. */
const nudge = (chat, text) => chat.messages.push({ role: 'user', content: text, _nudge: true });

/** The error for a run of replies that never got anywhere: they ran into the reply limit, or came back empty. */
const runError = (finish, run) => (finish === 'length'
  ? new ApiError('other', `The model used its whole reply limit on thinking and wrote no answer ${run} times in a row. Pick a lower thinking effort for this chat and try again.`)
  : new ApiError('other', `The model returned an empty reply ${run} times in a row (no text and no tool calls). Try again, or pick another model.`));

/** Runs one user turn to the end. Throws ApiError (kind "aborted" when the user stopped it). There is no step cap: RepeatGuard, LoopGuard and Stop end a turn that goes round in circles. */
export async function runTurn(chat, env) {
  const ws = chat.workspace || 'home';
  const app = ws !== 'home';
  const repeats = new RepeatGuard();
  let overflowRetried = false;
  let run = 0; // empty or cut-off replies in a row, with no working tool call or accepted answer between them
  let lowered = false; // after such a reply the requests use the model's lowest reasoning effort, until a tool call works
  let failed = 0; // rounds in a row without one working tool call
  let foldFailed = false; // a summary that failed is not asked for again on every step
  let loops = 0;
  let broken = 0;
  let silentEmptyRetry = false;
  let toolsOk = false;
  let wroteOk = false;
  let afterWriteNudge = false;
  let keepWorkingNudge = false;
  let verifyNudge = false;
  let announceNudge = false;
  let dirty = false; // an app file changed since the last app_verify
  let canVerify = true;
  // The reply limit the model takes, asked once a turn (again when the model changes).
  let limit = await replyLimit(chat.model);
  let limitFor = chat.model;
  // What run.js needs to decide whether the changes go live by themselves.
  const outcome = env.outcome || {};
  for (;;) {
    if (chat.model !== limitFor) { limitFor = chat.model; limit = await replyLimit(chat.model); }
    if (!foldFailed && X.shouldCompact(usedTokens(chat), contextWindow(chat.model))) {
      env.compacting?.(true);
      try { if (await fold(chat, env.key, env.signal)) repeats.reset(); else foldFailed = true; } finally { env.compacting?.(false); }
      env.update();
    }
    const msg = { role: 'assistant', content: '', _reasoning: '' };
    chat.messages.push(msg);
    let res;
    // One entry in the request log per request, whatever comes of it (chat.steps, context.js logStep).
    const effort = lowered ? lowestEffort(chat.model) || effortFor(chat.model, chat.effort) : effortFor(chat.model, chat.effort);
    const trace = {};
    const at = Date.now();
    let step = null;
    try {
      res = await complete({
        key: env.key, model: chat.model, effort, signal: env.signal, tools: toolDefs(chat), maxTokens: outputBudget(chat, limit), fast: !!chat.fast, sessionId: chat.id, trace,
        messages: apiMessages({ messages: chat.messages.slice(0, -1) }, chat.model, ws),
        on: (d) => { msg.content += d.text || ''; msg._reasoning += d.reasoning || ''; env.update(); },
      });
    } catch (e) {
      X.logStep(chat, X.stepOf({ kind: 'turn', model: chat.model, effort, at, trace, err: e, key: env.key }));
      const overflow = e instanceof ApiError && e.kind === 'context';
      // The connection or the provider gave up in the middle of an answer: ask again before bothering the user.
      const again = e instanceof ApiError && e.partial && broken < MAX_BROKEN;
      const loop = e instanceof ApiError && e.kind === 'loop';
      if (!msg.content || overflow || loop || again) chat.messages.pop();
      // The repeated text goes, or the model would read it and carry on with it.
      if (loop && loops < MAX_LOOPS) { loops++; nudge(chat, LOOP_NUDGE); env.update(); continue; }
      if (again) { env.update(); await pause(1000 * 2 ** broken++, env.signal); continue; }
      // The chat no longer fits: compact once and try the same request again.
      if (overflow && !overflowRetried) {
        overflowRetried = true;
        env.compacting?.(true);
        let ok = false;
        try { ok = await fold(chat, env.key, env.signal); } finally { env.compacting?.(false); }
        if (!ok) throw new ApiError('context', 'This chat no longer fits the model\'s context and could not be compacted. Start a new chat.');
        repeats.reset();
        env.update();
        continue;
      }
      throw e;
    }
    loops = 0;
    broken = 0;
    step = X.logStep(chat, X.stepOf({ kind: 'turn', model: chat.model, effort, at, trace, res, key: env.key }));
    noteUsage(chat, res.usage);
    msg.content = res.content;
    // Kept with the message: the reasoning goes back to the same model (prompt.js, context.js sendsReasoning).
    msg._reasoning = res.reasoning;
    msg._reasoning_details = res.reasoningDetails;
    msg._model = chat.model;
    msg._step = { finish: res.finish || null }; // a reply that did not finish sends no reasoning back (context.js sendsReasoning)
    const finish = res.finish;
    const empty = !res.content.trim() && !res.toolCalls.length;
    if (empty) {
      // No text and no tool calls: the model gave up or stalled. The next requests go at a lower reasoning effort.
      chat.messages.pop();
      noteDropped(chat, res.usage);
      env.update();
      if (finish !== 'length' && wroteOk) {
        if (!afterWriteNudge) { afterWriteNudge = true; nudge(chat, AFTER_WORK_NUDGE); continue; }
        return null;
      }
      run++;
      lowered = true;
      if (run >= MAX_RUN) throw runError(finish, run);
      if (finish === 'tool_calls' && !silentEmptyRetry) { silentEmptyRetry = true; continue; }
      if (finish !== 'length' && toolsOk && !wroteOk && !keepWorkingNudge) { keepWorkingNudge = true; nudge(chat, `${KEEP_WORKING_NUDGE}${thinkingTail(res)}`); continue; }
      nudge(chat, recoverNudge(res));
      continue;
    }
    silentEmptyRetry = false;
    if (res.toolCalls.length) msg.tool_calls = res.toolCalls;
    env.update();
    // Cut off in the middle of a tool call: the next requests go at a lower effort, as after an empty reply.
    if (res.finish === 'length' && res.toolCalls.some(badArgs)) lowered = true;
    if (!res.toolCalls.length) {
      // An app that was asked for and nothing written yet: a reply cut off by the limit goes on, as a run of cut-off replies.
      if (res.finish === 'length' && app && !wroteOk) {
        run++;
        lowered = true;
        if (run >= MAX_RUN) throw runError(finish, run);
        nudge(chat, CUT_TEXT_NUDGE);
        continue;
      }
      run = 0; // an accepted answer
      if (app && dirty && canVerify && !verifyNudge && res.finish !== 'length') { verifyNudge = true; nudge(chat, VERIFY_NUDGE); continue; }
      // An app that was asked for and nothing changed yet: text that only announces the work does not end the turn.
      if (app && !wroteOk && res.finish !== 'length' && !announceNudge && announces(res.content)) { announceNudge = true; nudge(chat, ANNOUNCE_NUDGE); continue; }
      return res.finish === 'length' ? 'The answer was cut off by the model\'s length limit.' : null;
    }
    let stuck = null;
    let worked = false;
    for (const call of res.toolCalls) {
      if (stuck || outcome.newApp) {
        if (badArgs(call)) call.function.arguments = '{}'; // skipped, but still part of the history
        chat.messages.push({ role: 'tool', tool_call_id: call.id, content: stuck ? STUCK_SKIPPED : 'skipped: the turn ended because a new app was started', _name: call.function.name, _args: {}, _status: 'error' });
        continue;
      }
      const badCall = badArgs(call);
      const t0 = Date.now();
      const rec = await runTool(chat, call, env, res.finish);
      step?.tools.push(X.toolStepOf(rec, Date.now() - t0));
      if (rec._status === 'ok') {
        toolsOk = true;
        worked = true;
        if (['app_write', 'app_edit', 'app_delete'].includes(rec._name)) { wroteOk = true; dirty = true; outcome.wrote = true; outcome.problem = 'The last changes were not checked.'; }
        if (['stage', 'write'].includes(def(call, ws)?.kind)) repeats.changed(rec._name, call.function.arguments);
        if (rec._name === 'app_verify') { dirty = false; canVerify = !rec.content.startsWith('NOT VERIFIED'); outcome.checked = true; outcome.problem = /^(FAIL|NOT CLEAN)/.test(rec.content) ? 'The checks found errors.' : ''; }
      }
      // A call that fails the same way again counts too. Broken arguments are not kept, so they cannot be compared.
      if (rec._status !== 'denied' && !badCall && def(call, ws)?.kind !== 'ask') {
        const v = repeats.check(rec._name, call.function.arguments, rec.content, rec._status === 'ok');
        if (v.note) rec.content += `\n\n${v.note}`;
        if (v.stop) { stuck = v.stop; rec.content += `\n\nnote: the turn stopped here because ${rec._name} kept returning this same result.`; }
      }
      chat.messages.push(rec);
      env.update();
    }
    // A working tool call ends the run and brings the user's own effort back.
    failed = worked ? 0 : failed + 1;
    if (failed >= MAX_FAILED && !stuck && !outcome.newApp) stuck = `I stopped: ${failed} steps in a row failed. The last errors are above; tell me how to continue.`;
    if (worked) { run = 0; lowered = false; } else if (res.finish === 'length') { run++; lowered = true; if (run >= MAX_RUN) throw runError(finish, run); }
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
}

const def = (call, ws) => T.find(call.function.name, ws);

export { compact, contextPercent } from './compaction.js?v=38';
