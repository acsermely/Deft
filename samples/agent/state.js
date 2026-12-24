// App state: the chats (persisted in IndexedDB), the current chat, the defaults, and a tiny change notifier.
import { allChats, putChat, delChat, getKv, setKv } from './db.js?v=37';
import { DEFAULT_MODEL, DEFAULT_EFFORT, loadRecent, loadStored, loadShares, refreshModels } from './models.js?v=37';

// state.ws is the current workspace ('home' or an app slug), state.open the open workspace tabs, state.last the chat last shown in each.
export const state = { chats: [], id: null, ws: 'home', open: ['home'], last: {}, settings: { model: DEFAULT_MODEL, effort: DEFAULT_EFFORT, fast: false, askFirst: false }, signedIn: false, loaded: false, first: false };
const subs = new Set();
let timer = 0;

export const onChange = (fn) => subs.add(fn);
export const emit = () => subs.forEach((fn) => fn());
export const current = () => state.chats.find((c) => c.id === state.id) || null;

export async function load() {
  state.chats = (await allChats()).sort((a, b) => b.updated - a.updated);
  for (const c of state.chats) { c.workspace ||= 'home'; c.steps ||= []; }
  Object.assign(state.settings, (await getKv('settings')) || {});
  state.first = !state.settings.welcomed && !state.chats.length; // view-chat.js offers its ideas only then
  await loadRecent();
  await loadStored();
  await loadShares();
  refreshModels().then(emit, () => undefined); // offline: the stored details stay in use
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

/** A new chat in a workspace (an empty one there is reused), which becomes the one its tab opens with. */
export function addChat(ws) {
  const reuse = state.chats.find((c) => c.workspace === ws && !c.messages.length);
  if (reuse) { state.last[ws] = reuse.id; return reuse; }
  const chat = { id: crypto.randomUUID(), workspace: ws, title: 'New chat', created: Date.now(), updated: Date.now(), messages: [], draft: '', model: state.settings.model, effort: state.settings.effort, fast: state.settings.fast, contextTokens: 0, cost: 0, steps: [] };
  state.chats.unshift(chat);
  state.last[ws] = chat.id;
  return chat;
}

/** Shows a new chat in the current workspace. */
export function newChat() {
  const chat = addChat(state.ws);
  state.id = chat.id;
  emit();
  return chat;
}

/** Adds a workspace's tab without going there. */
export function addTab(ws) {
  if (!state.open.includes(ws)) state.open.push(ws);
  saveWs();
  emit();
}

/** Goes to a chat, in whichever workspace it is. */
export function showChat(chat) {
  state.last[chat.workspace] = chat.id;
  openWorkspace(chat.workspace);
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
const waiting = new Set();
// A deleted chat may still have a save on its way; writing it would bring the chat back at the next start.
const storable = (chat) => state.chats.includes(chat) && (chat.messages.length || chat.draft);

/** Saves the chat at most every SAVE_MS. Empty chats are not stored. */
export function save(chat) {
  chat.updated = Date.now();
  waiting.add(chat);
  if (timer) return;
  timer = setTimeout(() => {
    timer = 0;
    lastSave = Date.now();
    for (const c of waiting) if (storable(c)) putChat(c).catch(() => undefined);
    waiting.clear();
  }, Math.max(0, SAVE_MS - (Date.now() - lastSave)));
}

export async function saveNow(chat) {
  waiting.delete(chat);
  if (!waiting.size) { clearTimeout(timer); timer = 0; }
  lastSave = Date.now();
  chat.updated = Date.now();
  if (storable(chat)) await putChat(chat);
}

export async function remove(id) {
  state.chats = state.chats.filter((c) => c.id !== id);
  await delChat(id);
  if (state.id === id) { state.id = chatsOf()[0]?.id || null; if (!state.id) newChat(); state.last[state.ws] = state.id; saveWs(); }
  emit();
}

/** Makes `model` the one new chats use, and the one of the current chat and of chats nothing was sent in yet. */
export function useModel(model) {
  setSettings({ model });
  for (const c of state.chats) if (c.id === state.id || !c.messages.length) c.model = model;
  emit();
}

/** A model the user took off their picks: new chats, and chats nothing was sent in yet, use `instead`. */
export function dropModel(id, instead) {
  if (state.settings.model === id) setSettings({ model: instead });
  for (const c of state.chats) if (c.model === id && !c.messages.length) c.model = instead;
  emit();
}

export function setSettings(patch) {
  Object.assign(state.settings, patch);
  setKv('settings', state.settings).catch(() => undefined);
}
