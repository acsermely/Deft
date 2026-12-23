// Undo for the user's own files. File changes run without asking, so before each one a copy of what it replaces or
// deletes is kept here, on the device. All changes of one turn are undone together. (Apps have their own: undo.js.)
import * as kv from './db.js?v=36';

const MAX_TURNS = 20;
const MAX_AGE = 7 * 24 * 60 * 60 * 1000;
const MAX_FILES = 300; // in one deleted folder
const MAX_TURN = 25e6; // bytes kept for one turn
const MAX_ALL = 100e6;

// Newest first: [{ id, at, n, size }]. Step i of a turn is stored under `fundo:<id>:<i>`, so a long turn never rewrites
// its earlier copies. A step: { files: [{ path, before, after }], dirs: [path], move: { from, to, after } }. `before` is
// bytes, or null when there was no file. `after` is the hash of what the change left, null when it left no file, and
// undefined when it is not known.
let index = [];
let ready = null;
let db = kv;
/** Tests have no IndexedDB: they bring a store in memory. */
export function useStore(store) { db = store; index = []; ready = null; }
const stepKey = (id, i) => `fundo:${id}:${i}`;
const bytes = (v) => (typeof v === 'string' ? new TextEncoder().encode(v) : new Uint8Array(v));
const inside = (path, dir) => path === dir || path.startsWith(`${dir}/`);

/** Loads what can be undone. Call before canUndo. */
export const load = () => (ready ||= db.getKv('fundo').then((v) => { index = v || []; return trim(); }).catch(() => undefined));
export const canUndo = (id) => index.some((t) => t.id === id && Date.now() - t.at < MAX_AGE);

async function trim() {
  let size = 0;
  const keep = index.filter((t, i) => { size += t.size; return i < MAX_TURNS && size <= MAX_ALL && Date.now() - t.at < MAX_AGE; });
  const gone = index.filter((t) => !keep.includes(t));
  index = keep;
  await db.setKv('fundo', index);
  for (const t of gone) for (let i = 0; i < t.n; i++) await db.delKv(stepKey(t.id, i));
}

/** What is at a path. A folder the user picked on Android answers not_granted for a path that does not exist. */
async function look(call, path) {
  try { return await call('files.stat', { path }); } catch (e) { if (e?.code === 'not_granted') return { exists: false }; throw e; }
}
const read = async (call, path) => bytes((await call('files.read', { path })).data);

async function hash(call, path) {
  try {
    if (!(await look(call, path)).exists) return null;
    return [...new Uint8Array(await crypto.subtle.digest('SHA-256', await read(call, path)))].join();
  } catch (e) { return undefined; }
}

/** Adds the file at `path`, or all of a folder, to the step. Throws when it is too much to keep. */
async function keep(call, step, path, room) {
  const s = await look(call, path);
  if (!s.exists) { step.files.push({ path, before: null }); return; }
  const todo = [{ path, isDir: s.isDir, size: s.size }];
  while (todo.length) {
    const f = todo.pop();
    if (f.isDir) {
      step.dirs.push(f.path);
      todo.push(...await call('files.listDir', { path: f.path }));
    } else {
      if (step.size + f.size > room) throw new Error('too big');
      const before = await read(call, f.path);
      step.size += before.length;
      step.files.push({ path: f.path, before });
    }
    if (step.files.length + step.dirs.length + todo.length > MAX_FILES) throw new Error('too many files');
  }
}

/** The changes of one turn. */
export function begin(call) {
  let turn = null;
  const paths = new Set();
  return {
    /** Call before a file tool runs. Returns null when what it takes away cannot be kept, else what to call after it. */
    async before(name, a) {
      const step = { files: [], dirs: [], move: null, size: 0 };
      if (name === 'mkdir') return { done: async () => undefined, drop: async () => undefined };
      const to = name === 'rename' ? [...String(a.path).split('/').slice(0, -1), a.name].join('/') : a.to;
      try {
        await load();
        const room = MAX_TURN - (turn?.size || 0);
        if (name === 'move' || name === 'rename') {
          step.move = { from: a.from ?? a.path, to };
          if ((await look(call, to)).exists) await keep(call, step, to, room);
        } else await keep(call, step, name === 'copy' ? to : a.path, room);
        if (!turn) { turn = { id: crypto.randomUUID(), at: Date.now(), n: 0, size: 0 }; index.unshift(turn); }
        turn.size += step.size;
        const key = stepKey(turn.id, turn.n);
        // Stored before the change, so a page closed in the middle still has the copy.
        await db.setKv(key, step);
        turn.n++;
        await trim();
        return {
          async done() {
            for (const f of step.files) f.after = name === 'delete' || step.move ? null : await hash(call, f.path);
            if (step.move) step.move.after = await hash(call, to);
            for (const p of step.move ? [to] : name === 'delete' ? [a.path] : step.files.map((f) => f.path)) paths.add(p);
            await db.setKv(key, step);
          },
          async drop() {
            turn.n--;
            turn.size -= step.size;
            await db.delKv(key);
            if (!turn.n) { index = index.filter((t) => t !== turn); turn = null; }
            await trim();
          },
        };
      } catch (e) { return null; }
    },
    /** What the chat shows under the reply: { id, changes }, or null when nothing changed. */
    result: () => (turn && paths.size ? { id: turn.id, changes: paths.size } : null),
  };
}

async function restore(call, { path, before }) {
  if (before === null) { if ((await look(call, path)).exists) await call('files.delete', { path }); return; }
  await call('files.write', { path, data: before });
}

/** Puts the files back as they were before turn `id`. Throws a readable Error, before touching anything when it can. */
export async function undo(call, id) {
  await load();
  const turn = canUndo(id) && index.find((t) => t.id === id);
  if (!turn) throw new Error('This change is too old to undo.');
  const steps = [];
  for (let i = turn.n - 1; i >= 0; i--) steps.push(await db.getKv(stepKey(id, i)));
  if (steps.some((s) => !s)) throw new Error('The copies for this change are gone.');
  // Each file must still be as the turn left it. Only the last step that touched a path says how that was.
  const touched = [];
  const seen = (path) => touched.some((t) => inside(path, t));
  const check = async (path, after) => {
    if (after === undefined || seen(path)) return;
    const now = await hash(call, path);
    if (now !== undefined && now !== after) throw new Error(`${path} was changed since. Nothing was undone.`);
  };
  for (const s of steps) {
    if (s.move) {
      await check(s.move.to, s.move.after);
      if (!seen(s.move.from) && (await look(call, s.move.from)).exists) throw new Error(`${s.move.from} exists again. Nothing was undone.`);
      touched.push(s.move.from, s.move.to);
    }
    for (const f of s.files) await check(f.path, f.after);
    touched.push(...s.files.map((f) => f.path));
  }
  for (const s of steps) {
    if (s.move) await call('files.move', { from: s.move.to, to: s.move.from });
    for (const path of s.dirs) await call('files.mkdir', { path });
    for (const f of s.files) await restore(call, f);
  }
  index = index.filter((t) => t !== turn);
  await db.setKv('fundo', index);
  for (let i = 0; i < turn.n; i++) await db.delKv(stepKey(id, i));
}
