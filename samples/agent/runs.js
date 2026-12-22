// Which chats are working right now. Each chat has at most one run, several chats can run at once (builds mostly wait for
// the model, so one page carries them), and two chats never change the same app: they would share its draft.
export const MAX_RUNS = 3;

/** chat id -> { chat, ctrl, cards, compacting }. cards: what waits for the user, { id, tool, args, preview?, kind, run, resolve }. */
const runs = new Map();
/** chat id -> { kind, message }: why its last turn stopped. */
const errors = new Map();

export const runOf = (chat) => (chat && runs.get(chat.id)) || null;
export const allRuns = () => [...runs.values()];
export const busyIn = (ws) => allRuns().some((r) => r.chat.workspace === ws);

/** 'ask' when a chat of this workspace waits for the user, 'busy' when one works, else ''. */
export function statusIn(ws) {
  const mine = allRuns().filter((r) => r.chat.workspace === ws);
  return mine.some((r) => r.cards.length) ? 'ask' : mine.length ? 'busy' : '';
}

/** The chat of this workspace that waits for the user, if any. */
export const askingIn = (ws) => allRuns().find((r) => r.chat.workspace === ws && r.cards.length)?.chat || null;

export const errorOf = (chat) => (chat && errors.get(chat.id)) || null;
export const setError = (chat, e) => { if (e) errors.set(chat.id, e); else errors.delete(chat.id); };

/** Why this chat cannot start a turn now, in words for the user, or ''. */
export function whyNot(chat) {
  if (runs.has(chat.id)) return 'This chat is still working. Wait for it, or stop it first.';
  if (chat.workspace !== 'home' && busyIn(chat.workspace)) return 'Another chat is changing this app. Wait for it, or stop it first.';
  return runs.size >= MAX_RUNS ? `${MAX_RUNS} chats are working already. Wait for one, or stop it first.` : '';
}

export function begin(chat) {
  const r = { chat, ctrl: new AbortController(), cards: [], compacting: false };
  runs.set(chat.id, r);
  errors.delete(chat.id);
  return r;
}

/** The run goes on in another chat; the one it came from is free again. */
export function moveTo(r, chat) {
  runs.delete(r.chat.id);
  r.chat = chat;
  runs.set(chat.id, r);
}

const decline = (cards) => { for (const c of cards) c.resolve(c.kind === 'write' ? false : null); };

export function end(r) {
  decline(r.cards.splice(0));
  if (runs.get(r.chat.id) === r) runs.delete(r.chat.id);
}

/** Asks the turn to stop; it ends by itself soon after. */
export function abort(r) {
  r.ctrl.abort();
  decline(r.cards.splice(0));
}
