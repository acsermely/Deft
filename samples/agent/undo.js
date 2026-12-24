// Undo for app workspaces, kept entirely here: the bridge only reads, writes and applies files. Before the agent first
// changes a file, its live text is noted; when the changes go live, the old and new text of each become one snapshot.
// Undo writes the old text back through the same bridge calls. Kept small: MAX snapshots per app, MAX_AGE old.
import { getKv, setKv } from './db.js?v=38';

const MAX = 10;
const MAX_AGE = 7 * 24 * 60 * 60 * 1000;

// slug -> { base: { path: text }, web: whether staged changes were written after a web page was read, held: why they wait for the user, list: [{ id, at, files: { path: { before, after } } }] }, newest first. A text of null
// means no such file; undefined means it could not be read as text, so that change cannot be undone.
let all = null;
const load = () => (all ||= getKv('undo').then((v) => {
  const data = v || {};
  for (const slug of Object.keys(data)) data[slug].list = fresh(data[slug].list);
  return data;
}, () => ({})));
const fresh = (list) => list.filter((s) => Date.now() - s.at < MAX_AGE).slice(0, MAX);
const persist = (data) => setKv('undo', data).catch(() => undefined);

async function entry(slug) {
  const data = await load();
  data[slug] ||= { base: {}, list: [] };
  data[slug].list = fresh(data[slug].list);
  return data[slug];
}

async function text(dev, slug, path) {
  try { return await dev('read', { slug, path }); } catch (e) { return { data: /no such file/i.test(e?.message || '') ? null : undefined }; }
}

/** Call before each staged write: remembers the live text of a file the first time it changes. */
export async function noteBefore(dev, slug, path) {
  const e = await entry(slug);
  if (path in e.base) return;
  const r = await text(dev, slug, path);
  // Already staged but never noted: what is live is unknown.
  e.base[path] = r.staged ? undefined : r.data;
  await persist(await load());
}

/** The text that is live now, also while the file has staged changes. Undefined when it is not known. */
export async function liveText(dev, slug, path) {
  const e = await entry(slug);
  if (path in e.base) return e.base[path];
  const r = await text(dev, slug, path);
  return r.staged ? undefined : r.data;
}

/** Notes that this app's staged changes come from a chat that read a web page. Kept until they are applied or discarded. */
export async function markWeb(slug) {
  const e = await entry(slug);
  if (e.web) return;
  e.web = true;
  await persist(await load());
}
export const fromWeb = async (slug) => !!(await entry(slug)).web;

/** Why the staged changes wait for the user ('' when they do not). Stored, because the page may be closed before the user answers. */
export async function setHeld(slug, why) {
  const e = await entry(slug);
  if ((e.held || '') === why) return;
  e.held = why;
  await persist(await load());
}
export const heldFor = async (slug) => (await entry(slug)).held || '';

/** Forgets the noted texts: the staged changes were discarded. */
export async function forgetBefore(slug) {
  const e = await entry(slug);
  e.base = {};
  e.web = false;
  e.held = '';
  await persist(await load());
}

/** Turns the changes that just went live into a snapshot. Returns its id, or null when they cannot be undone. */
export async function record(dev, slug, changes) {
  const e = await entry(slug);
  const files = {};
  for (const c of changes) files[c.path] = { before: e.base[c.path], after: (await text(dev, slug, c.path)).data };
  const whole = Object.values(files).every((f) => f.before !== undefined && f.after !== undefined);
  const id = crypto.randomUUID();
  e.base = {};
  e.web = false;
  e.held = '';
  // Undo goes back in order, so nothing before a change that cannot be undone can be undone either.
  e.list = whole ? fresh([{ id, at: Date.now(), files }, ...e.list]) : [];
  await persist(await load());
  return whole ? id : null;
}

export const ids = async (slug) => (await entry(slug)).list.map((s) => s.id);

/** Puts the files back as they were before snapshot `id`, taking every later one back with it. Throws a readable Error. */
export async function undo(dev, slug, id) {
  const e = await entry(slug);
  const at = e.list.findIndex((s) => s.id === id);
  if (at < 0) throw new Error('This change is too old to undo.');
  if ((await dev('staged', { slug })).changes.length) throw new Error('Apply or discard the waiting changes first.');
  // Newest first: `after` stays from the newest snapshot of a file, `before` ends up from the oldest.
  const files = {};
  for (const s of e.list.slice(0, at + 1)) for (const [path, f] of Object.entries(s.files)) files[path] = { after: files[path] ? files[path].after : f.after, before: f.before };
  const todo = [];
  for (const [path, f] of Object.entries(files)) {
    const now = (await text(dev, slug, path)).data;
    if (now === f.before) continue;
    if (now !== f.after) throw new Error(`${path} was changed by something else since. Nothing was undone.`);
    todo.push([path, f.before]);
  }
  if (todo.length) {
    let done = false;
    try {
      for (const [path, before] of todo) await (before === null ? dev('delete', { slug, path }) : dev('write', { slug, path, content: before }));
      done = (await dev('apply', { slug })).applied;
    } finally { if (!done) await dev('discard', { slug }).catch(() => undefined); }
    if (!done) throw new Error('Nothing was undone.');
  }
  e.list = e.list.slice(at + 1);
  e.base = {};
  e.web = false;
  e.held = '';
  await persist(await load());
}
