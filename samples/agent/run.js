// Running turns, several chats at once (runs.js): send, stop, retry, the approval cards, keeping the page alive in the
// background (foreground service) and telling the user when a chat they are not looking at finished or needs them.
import { call, on } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { runTurn } from './harness.js?v=39';
import { compact } from './compaction.js?v=39';
import { ApiError } from './api.js?v=39';
import { loadKey } from './keys.js?v=39';
import { state, current, emit, save, saveNow, showChat, setSettings } from './state.js?v=39';
import { hasVision } from './models.js?v=39';
import { autoApply, held } from './develop.js?v=39';
import { begin as beginFiles } from './file-undo.js?v=39';
import { startBuild } from './new-app.js?v=39';
import { runOf, allRuns, whyNot, begin, moveTo, end, abort, setError } from './runs.js?v=39';

/**
 * Whether the user has really left the app. While the foreground service runs, the host reports the page as visible so
 * timers keep going, so document.visibilityState lies; the launcher's foreground.visible says whether the user is
 * looking. An older launcher has no such call: then page focus has to do.
 */
async function away() {
  try { return !(await call('foreground.visible')).visible; } catch (e) { return document.visibilityState === 'hidden' || !document.hasFocus(); }
}

const PREFIX = 'chat-';
const posted = new Set();

async function post(chat, title, body) {
  const id = PREFIX + chat.id;
  posted.add(id);
  try { await call('notifications.post', { title, body, id }); } catch (e) { /* not granted or notifications off: the app still works */ }
}

/** The user is back: takes the notifications of this visit away. */
export function clearNotices() {
  for (const id of posted) call('notifications.cancel', { id }).catch(() => undefined);
  posted.clear();
}

/** Tells the user about a chat they are not looking at: a notification when they left the app, else a toast that leads there. */
function tell(chat, gone, title, body, short) {
  if (gone) post(chat, title, body);
  else if (current() !== chat && state.chats.includes(chat)) toast(short, { action: { label: 'Show', run: () => showChat(chat) } });
}

// One foreground service keeps the page alive for every run: on with the first, off after the last. The calls go one
// after the other, so a run that ends while another begins cannot switch it off.
const alive = new Set();
let service = Promise.resolve();
let serviceOn = false;
function keepAlive() {
  service = service.then(async () => {
    if (!alive.size) { if (serviceOn) { serviceOn = false; await call('foreground.stop'); } }
    // Shown as "Agent: Working". No chat titles: the notification is readable on the lock screen.
    else if (!serviceOn) { await call('foreground.start', { type: 'dataSync', title: 'Working', text: 'Tap to open the Agent.' }); serviceOn = true; }
  }).catch(() => undefined); // the turn simply stops when the app is left
  return service;
}

export function init() {
  on('foreground.stopped', () => { serviceOn = false; });
  on('notifications.action', (p) => {
    const chat = p?.action === 'tap' && state.chats.find((c) => PREFIX + c.id === p.id);
    if (chat) showChat(chat);
  });
}

function env(chat, key, r) {
  const wait = (card, kind) => new Promise((resolve) => { r.cards.push({ ...card, kind, run: r, resolve }); emit(); });
  return {
    key,
    signal: r.ctrl.signal,
    update: () => { save(chat); emit(); },
    attention: async (what) => tell(chat, await away(), 'Agent needs you', what === 'approval' ? `Approve or deny a step in "${chat.title}".` : 'Open the app to continue.', `"${chat.title}" needs you`),
    compacting: (is) => { r.compacting = is; emit(); },
    askFirst: () => !!state.settings.askFirst,
    approve: (card) => wait(card, 'write'),
    // false, 'once' or 'chat' (every page of this site, for this chat).
    approveSite: (card) => wait(card, 'site'),
    ask: (card) => wait(card, 'ask'),
  };
}

/**
 * One turn, then its changes go live if it finished cleanly. The reply it belongs to remembers the apply, so the chat
 * can offer Undo there. A turn that neither wrote nor checked anything leaves changes that were already waiting alone;
 * one that checked them puts them live, so "continue" after a Stop finishes the job.
 */
async function turn(chat, e, r, key) {
  const outcome = { wrote: false, problem: '', files: beginFiles(call) };
  let note;
  try { note = await runTurn(chat, { ...e, outcome }); } finally {
    // Also after Stop or an error: what was changed until then can be undone.
    const done = outcome.files.result();
    if (done) markApplied(chat, done);
  }
  if (outcome.newApp) {
    // The same run goes on in the new app's chat: the foreground service that keeps it alive may not start again later.
    await saveNow(chat);
    const next = startBuild(chat, outcome.newApp);
    moveTo(r, next);
    emit();
    return turn(next, env(next, key, r), r, key);
  }
  const slug = chat.workspace || 'home';
  if (slug === 'home' || !(outcome.wrote || outcome.checked)) return note;
  const applied = await autoApply(slug, note ? 'The agent did not finish.' : outcome.problem, r.ctrl.signal);
  if (applied) markApplied(chat, applied);
  return note;
}

/** Remembers on the chat's last reply what went live with it: { id, changes }. */
export function markApplied(chat, r) {
  const m = chat.messages.findLast((x) => x.role === 'assistant');
  if (m) m._applied = { id: r.id, changes: r.changes };
}

/** After an undo: tells the model, which otherwise believes its edits are still in the files. */
export function noteUndone(chat, what = 'to this app: its files are') {
  chat.messages.push({ role: 'user', content: `The user undid changes you had made ${what} back to an earlier version. Read a file again before you edit it.`, _nudge: true });
  saveNow(chat);
}

/** Runs `work` as the chat's turn, or says why it cannot start. Returns whether it started. */
function drive(first, work, prepare) {
  const why = whyNot(first);
  if (why) { toast(why); return false; }
  prepare?.();
  const r = begin(first);
  emit();
  go(r, work);
  return true;
}

async function go(r, work) {
  alive.add(r);
  await keepAlive();
  let note = null;
  let error = null;
  try {
    const key = await loadKey();
    note = await work(env(r.chat, key, r), key);
  } catch (e) {
    if (!(e instanceof ApiError && e.kind === 'aborted')) error = { kind: e.kind || 'other', message: e.message || 'Something went wrong.' };
  } finally {
    const { chat } = r; // a turn that started a new app ended in that app's chat
    if (note) error = { kind: 'note', message: note };
    end(r);
    setError(chat, error);
    emit();
    // Decide whether the user is gone BEFORE the foreground service stops: with it running the page counts as visible.
    const gone = await away();
    alive.delete(r);
    await keepAlive();
    await saveNow(chat);
    emit();
    if (error) tell(chat, gone, 'Agent stopped', error.message, `"${chat.title}" stopped`);
    else if (!r.ctrl.signal.aborted) {
      const waits = held.has(chat.workspace);
      tell(chat, gone, 'Agent finished', waits ? `The changes in "${chat.title}" wait for you.` : `Done in "${chat.title}".`, waits ? `The changes in "${chat.title}" wait for you` : `"${chat.title}" is done`);
    }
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

/** Sends a message in the shown chat. False when it cannot start now; nothing was taken then. */
export function send(text, atts = []) {
  const chat = current();
  if (!chat) return false;
  return drive(chat, (e, key) => turn(chat, e, runOf(chat), key), () => {
    chat.messages.push(userMessage(text, atts, chat.model));
    if (chat.title === 'New chat') chat.title = (text || atts[0]?.name || 'New chat').replace(/\s+/g, ' ').slice(0, 40);
    chat.draft = '';
  });
}

export const retry = () => { const chat = current(); if (chat) drive(chat, (e, key) => turn(chat, e, runOf(chat), key)); };
export const stop = (chat = current()) => { const r = runOf(chat); if (r) { abort(r); emit(); } };
export const stopAll = () => { allRuns().forEach(abort); emit(); };

export function compactChat() {
  const chat = current();
  if (chat) drive(chat, async (e, key) => { await compact(chat, key, e.signal); return null; });
}

/** Resolves a waiting card. `all` also switches asking off. */
export function answer(card, value, all = false) {
  const r = card.run;
  r.cards = r.cards.filter((c) => c !== card);
  card.resolve(value);
  if (all) {
    setSettings({ askFirst: false });
    for (const c of r.cards.filter((x) => x.kind === 'write')) c.resolve(true);
    r.cards = r.cards.filter((x) => x.kind !== 'write');
  }
  emit();
}
