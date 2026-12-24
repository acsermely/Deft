// Starting a new app from the Home chat: Home has no app tools, so build_app creates the app and the same turn goes on in
// that app's own workspace, with the user's words.
import { dev } from './develop.js?v=37';
import { state, openWorkspace, addChat, addTab, saveNow } from './state.js?v=37';

const NAME_MAX = 40;
const TRIES = 20;
const cleanName = (v) => String(v || '').replace(/[^\p{L}\p{N} &'+-]/gu, ' ').replace(/\s+/g, ' ').trim().slice(0, NAME_MAX);

/** The folder name for an app name: "Água Tracker!" is agua-tracker, and a name with no Latin letters is my-app. */
export const slugFor = (name) => name.normalize('NFKD').toLowerCase().replace(/[\u0300-\u036f']/g, '').replace(/[^a-z0-9]+/g, '-').slice(0, 32).replace(/^-+|-+$/g, '') || 'my-app';

/** Creates an empty app named after `name` (with a number when that is taken): { slug, name, messages }. */
export async function createApp({ name, messages }) {
  const shown = cleanName(name) || 'My App';
  const base = slugFor(shown);
  for (let i = 1; ; i++) {
    try {
      const r = await dev('create', { name: i === 1 ? base : `${base}-${i}` });
      return { slug: r.slug, name: shown, messages: Math.min(Math.max(Math.floor(Number(messages)) || 1, 1), 6) };
    } catch (e) {
      if (i >= TRIES || !/already exists/i.test(e?.message || '')) throw e;
    }
  }
}

/** The user's last `n` messages, as they wrote them. */
export const requestOf = (chat, n) => chat.messages.filter((m) => m.role === 'user' && !m._nudge && !m._summary).slice(-n).map((m) => structuredClone(m));

/**
 * Gives the new app its tab with the request in its chat and returns that chat. The user is taken there only from the chat
 * that asked for it: they may be reading or typing somewhere else by now. Only the user's own messages go over,
 * never the model's wording: in the new chat they count as the user's instructions, and the Home model may have read
 * files or pages that try to give some.
 */
export function startBuild(from, app) {
  const chat = addChat(app.slug);
  Object.assign(chat, { title: app.name, model: from.model, effort: from.effort, fast: from.fast });
  chat.messages.push(
    { role: 'user', content: `This app was just created for the request that follows and holds only the starter files. Its name for the user is "${app.name}": set it as "name" in manifest.json and as the page title.`, _nudge: true },
    ...requestOf(from, app.messages),
  );
  saveNow(chat);
  if (state.id === from.id) openWorkspace(app.slug); else addTab(app.slug);
  return chat;
}
