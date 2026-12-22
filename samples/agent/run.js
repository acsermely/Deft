// Running a turn: send, stop, retry, the approval cards, keeping the page alive in the background (foreground
// service) and telling the user when it finished or needs them while the app is hidden (notification).
import { call } from '/_barebone/v1/bridge.js';
import { runTurn } from './harness.js?v=23';
import { compact } from './compaction.js?v=23';
import { ApiError } from './api.js?v=23';
import { loadKey } from './keys.js?v=23';
import { state, current, emit, save, saveNow } from './state.js?v=23';
import { hasVision } from './models.js?v=23';
import { autoApply, held } from './develop.js?v=23';

/** run.cards: approval and ask cards waiting for the user, { id, tool, args, preview?, kind, resolve }. */
export const run = { chatId: null, busy: false, ctrl: null, cards: [], error: null, compacting: false };

/**
 * Whether the user has really left the app. While the foreground service runs, the host reports the page as visible so
 * timers keep going, so document.visibilityState lies; the launcher's foreground.visible says whether the user is
 * looking. An older launcher has no such call: then page focus has to do.
 */
async function away() {
  try { return !(await call('foreground.visible')).visible; } catch (e) { return document.visibilityState === 'hidden' || !document.hasFocus(); }
}

async function post(title, body) {
  try { await call('notifications.post', { title, body, id: 'agent-turn' }); } catch (e) { /* not granted or notifications off: the app still works */ }
}

async function keepAlive(on, text) {
  try {
    if (on) await call('foreground.start', { type: 'dataSync', title: 'Agent is working', text: String(text).slice(0, 100) });
    else await call('foreground.stop');
  } catch (e) { /* the turn simply stops when the app is left */ }
}

function env(chat, key, ctrl) {
  return {
    key,
    signal: ctrl.signal,
    update: () => { save(chat); emit(); },
    attention: async (what) => { if (await away()) post('Agent needs you', what === 'approval' ? `Approve or deny a step in "${chat.title}".` : 'Open the app to continue.'); },
    compacting: (on) => { run.compacting = on; emit(); },
    approve: (card) => new Promise((resolve) => { run.cards.push({ ...card, kind: 'write', resolve }); emit(); }),
    // false, 'once' or 'chat' (every page of this site, for this chat).
    approveSite: (card) => new Promise((resolve) => { run.cards.push({ ...card, kind: 'site', resolve }); emit(); }),
    ask: (card) => new Promise((resolve) => { run.cards.push({ ...card, kind: 'ask', resolve }); emit(); }),
  };
}

function fail(e) {
  if (e instanceof ApiError && e.kind === 'aborted') return;
  run.error = { kind: e.kind || 'other', message: e.message || 'Something went wrong.' };
}

/**
 * One turn, then its changes go live if it finished cleanly. The reply it belongs to remembers the apply, so the chat
 * can offer Undo there. A turn that wrote nothing leaves changes that were already waiting alone.
 */
async function turn(chat, e, ctrl) {
  const outcome = { wrote: false, problem: '' };
  const note = await runTurn(chat, { ...e, outcome });
  const slug = chat.workspace || 'home';
  if (slug === 'home' || !outcome.wrote) return note;
  const r = await autoApply(slug, note ? 'The agent did not finish.' : outcome.problem, ctrl.signal);
  if (r) markApplied(chat, r);
  return note;
}

/** Remembers on the chat's last reply what went live with it: { id, changes }. */
export function markApplied(chat, r) {
  const m = chat.messages.findLast((x) => x.role === 'assistant');
  if (m) m._applied = { id: r.id, changes: r.changes };
}

/** After an undo: tells the model, which otherwise believes its edits are still in the files. */
export function noteUndone(chat) {
  chat.messages.push({ role: 'user', content: 'The user undid changes you had made to this app: its files are back to an earlier version. Read a file again before you edit it.', _nudge: true });
  saveNow(chat);
}

async function drive(chat, work) {
  if (run.busy) return;
  run.busy = true;
  run.chatId = chat.id;
  run.error = null;
  const ctrl = new AbortController();
  run.ctrl = ctrl;
  emit();
  await keepAlive(true, chat.title);
  let note = null;
  try {
    const key = await loadKey();
    note = await work(env(chat, key, ctrl), key, ctrl);
  } catch (e) {
    fail(e);
  } finally {
    for (const c of run.cards) c.resolve(c.kind === 'write' ? false : null);
    Object.assign(run, { busy: false, ctrl: null, cards: [], compacting: false });
    if (note) run.error = { kind: 'note', message: note };
    // Decide whether the user is gone BEFORE the foreground service stops: with it running the page counts as visible.
    const gone = await away();
    await keepAlive(false);
    await saveNow(chat);
    emit();
    if (gone && !run.error) post('Agent finished', held.has(chat.workspace) ? `The changes in "${chat.title}" wait for you.` : `Done in "${chat.title}".`);
    else if (gone) post('Agent stopped', run.error.message);
  }
}

/** A user message with its attachments: images as data URLs for a model that can see, text files inlined as data. */
export function userMessage(text, atts, model) {
  const files = atts.filter((a) => a.kind === 'text').map((a) => `\n\n[Attached file: ${a.name}]\n${a.text}`).join('');
  const images = atts.filter((a) => a.kind === 'image');
  const body = `${text}${files}`.trim() || 'See the attachment.';
  const m = { role: 'user', content: body, _text: text, _atts: atts.map((a) => ({ name: a.name, thumb: a.thumb })) };
  if (images.length && hasVision(model)) m.content = [{ type: 'text', text: body }, ...images.map((a) => ({ type: 'image_url', image_url: { url: a.dataUrl } }))];
  else if (images.length) m.content = `${body}\n\n[${images.length} image(s) attached, but this model cannot see images]`;
  return m;
}

export async function send(text, atts = []) {
  const chat = current();
  if (!chat || run.busy) return;
  chat.messages.push(userMessage(text, atts, chat.model));
  if (chat.title === 'New chat') chat.title = (text || atts[0]?.name || 'New chat').replace(/\s+/g, ' ').slice(0, 40);
  chat.draft = '';
  await drive(chat, (e, key, ctrl) => turn(chat, e, ctrl));
}

export const retry = () => { const chat = current(); if (chat && !run.busy) drive(chat, (e, key, ctrl) => turn(chat, e, ctrl)); };
export const stop = () => { run.ctrl?.abort(); for (const c of run.cards.splice(0)) c.resolve(c.kind === 'write' ? false : null); emit(); };

export async function compactChat() {
  const chat = current();
  if (!chat || run.busy) return;
  run.compacting = true;
  await drive(chat, async (e, key, ctrl) => { await compact(chat, key, ctrl.signal); return null; });
}

/** Resolves the first waiting card. `all` also switches on "allow file changes for this chat". */
export function answer(card, value, all = false) {
  const chat = current();
  if (all && chat) chat.allowEdits = true;
  run.cards = run.cards.filter((c) => c !== card);
  card.resolve(value);
  if (all) for (const c of run.cards.splice(0).filter((x) => x.kind === 'write')) c.resolve(true);
  emit();
}

export const isSignedIn = () => state.signedIn;
