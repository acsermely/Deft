// App state: the chats (persisted in IndexedDB), the current chat, the defaults, and a tiny change notifier.
import { allChats, putChat, delChat, getKv, setKv } from './db.js?v=20';
import { DEFAULT_MODEL, DEFAULT_EFFORT, loadRecent } from './models.js?v=20';

// state.ws is the current workspace ('home' or an app slug), state.open the open workspace tabs, state.last the chat last shown in each.
export const state = { chats: [], id: null, ws: 'home', open: ['home'], last: {}, settings: { model: DEFAULT_MODEL, effort: DEFAULT_EFFORT }, signedIn: false, loaded: false };
const subs = new Set();
let timer = 0;

export const onChange = (fn) => subs.add(fn);
export const emit = () => subs.forEach((fn) => fn());
export const current = () => state.chats.find((c) => c.id === state.id) || null;

export async function load() {
  state.chats = (await allChats()).sort((a, b) => b.updated - a.updated);
  for (const c of state.chats) c.workspace ||= 'home';
  Object.assign(state.settings, (await getKv('settings')) || {});
  await loadRecent();
  const w = (await getKv('workspaces')) || {};
  state.open = ['home', ...(w.open || []).filter((s) => s !== 'home')];
  state.ws = state.open.includes(w.ws) ? w.ws : 'home';
  state.last = w.last || {};
  const last = state.chats.find((c) => c.id === state.last[state.ws] && c.workspace === state.ws) || chatsOf()[0];
  state.id = last?.id || null;
  if (!state.id) newChat();
  state.loaded = true;
  emit();
}

export const chatsOf = (ws = state.ws) => state.chats.filter((c) => c.workspace === ws);
const saveWs = () => setKv('workspaces', { open: state.open, ws: state.ws, last: state.last }).catch(() => undefined);

/** A new chat in the current workspace (an empty one there is reused). */
export function newChat() {
  const reuse = state.chats.find((c) => c.workspace === state.ws && !c.messages.length);
  if (reuse) { state.id = reuse.id; emit(); return reuse; }
  const chat = { id: crypto.randomUUID(), workspace: state.ws, title: 'New chat', created: Date.now(), updated: Date.now(), messages: [], draft: '', allowEdits: false, model: state.settings.model, effort: state.settings.effort, contextTokens: 0, cost: 0 };
  state.chats.unshift(chat);
  state.id = chat.id;
  state.last[state.ws] = chat.id;
  emit();
  return chat;
}

/** Shows a workspace (opening its tab when needed) with its last chat, or a new one. */
export function openWorkspace(ws) {
  if (!state.open.includes(ws)) state.open.push(ws);
  state.ws = ws;
  const last = state.chats.find((c) => c.id === state.last[ws] && c.workspace === ws) || chatsOf(ws)[0];
  state.id = last?.id || null;
  if (!state.id) newChat();
  state.last[ws] = state.id;
  saveWs();
  emit();
}

/** Closes an app workspace's tab (its chats stay in the history). */
export function closeWorkspace(ws) {
  if (ws === 'home') return;
  state.open = state.open.filter((s) => s !== ws);
  if (state.ws === ws) openWorkspace('home'); else { saveWs(); emit(); }
}

export function select(id) {
  state.id = id;
  state.last[state.ws] = id;
  saveWs();
  emit();
}

// Saves are throttled, not debounced: while a reply streams, calls come on every token and a debounce would never fire,
// so at most one write goes out per SAVE_MS and it writes the chat as it is when the timer fires. saveNow ends the stream.
const SAVE_MS = 2000;
let lastSave = 0;

/** Saves the chat at most every SAVE_MS. Empty chats are not stored. */
export function save(chat) {
  chat.updated = Date.now();
  if (timer) return;
  timer = setTimeout(() => {
    timer = 0;
    lastSave = Date.now();
    if (chat.messages.length || chat.draft) putChat(chat).catch(() => undefined);
  }, Math.max(0, SAVE_MS - (Date.now() - lastSave)));
}

export async function saveNow(chat) {
  clearTimeout(timer);
  timer = 0;
  lastSave = Date.now();
  chat.updated = Date.now();
  if (chat.messages.length || chat.draft) await putChat(chat);
}

export async function remove(id) {
  state.chats = state.chats.filter((c) => c.id !== id);
  await delChat(id);
  if (state.id === id) { state.id = chatsOf()[0]?.id || null; if (!state.id) newChat(); state.last[state.ws] = state.id; saveWs(); }
  emit();
}

export function setSettings(patch) {
  Object.assign(state.settings, patch);
  setKv('settings', state.settings).catch(() => undefined);
}
