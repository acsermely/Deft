// Tool executors: each takes the model's arguments, makes bridge calls and returns text for the model.
// Errors are thrown with the bridge's message; the harness turns them into a tool result the model can react to.
import { call, supports } from '/_barebone/v1/bridge.js';
import { webFetch } from './web.js?v=38';
import { diffLines } from './diff.js?v=38';
import { TOOL_OUT, readStart, readLimit, formatPage, readWhole, listed } from './read-page.js?v=38';
import { searchMax, formatMatches, globMax, pathsText } from './search-format.js?v=38';
import { similarPaths } from './similar.js?v=38';
import { planEditText, runEdit, editSummary } from './file-edit.js?v=38';

// Keeps a byte-order mark: an edit saves the whole text back, and must not drop it.
const dec = new TextDecoder('utf-8', { ignoreBOM: true });
// The bridge reads no further than this, so a longer file would be saved back without its end.
const MAX_EDIT_BYTES = 5 * 1024 * 1024;
const text = (v) => (typeof v === 'string' ? v : v ? dec.decode(v) : '');
const need = (a, ...names) => { for (const n of names) if (typeof a[n] !== 'string') throw new Error(`Missing argument: ${n}`); };
// Text longer than the output limit is cut here, so no tool result goes past TOOL_OUT without a note.
export const clip = (s, n = TOOL_OUT) => (s.length > n ? `${s.slice(0, n)}\n[cut: ${s.length - n} more characters]` : s);

let opened = null;
/** Asks once per visit for all of the user's files. After a no, or in an older launcher, picked folders still work. */
export const openFiles = () => (opened ||= supports('files.allowAll') ? call('files.allowAll').catch(() => undefined) : Promise.resolve());

async function places() {
  const v = await call('files.listVolumes');
  if (!v?.length) return 'No places yet. Ask the user to grant a folder (pick_folder).';
  return v.map((p) => `${p.name}: ${p.path}`).join('\n');
}

async function ls({ path }) {
  need({ path }, 'path');
  const rows = await call('files.listDir', { path });
  if (!rows.length) return '(empty folder)';
  return listed(rows.map((r) => `${r.isDir ? 'dir ' : 'file'} ${r.path}${r.isDir ? '' : `  ${r.size} B`}`), { what: 'entries', more: 'List a subfolder to see them.' });
}

// A path that does not exist: the answer names up to three similar paths from its folder, so a typo costs one call.
async function missing(path, err) {
  const s = await call('files.stat', { path }).catch(() => null);
  if (!s || s.exists) throw err;
  const dir = path.includes('/') ? path.slice(0, path.lastIndexOf('/')) || '/' : '.';
  const rows = await call('files.listDir', { path: dir }).catch(() => []);
  const near = similarPaths(path, rows.map((r) => r.path));
  throw new Error(`No such file: ${path}.${near.length ? ` Similar: ${near.join(', ')}.` : ''} Check the folder with ls.`);
}

async function read({ path, offset, limit }) {
  need({ path }, 'path');
  const start = readStart(offset);
  const r = await call('files.read', { path, offset: start, limit: readLimit(limit) }).catch((e) => missing(path, e));
  return formatPage({ data: text(r.data), truncated: r.truncated, totalLines: r.totalLines }, start, `, type ${r.mime || 'text'}`);
}

async function stat({ path }) {
  const s = await call('files.stat', { path });
  return s.exists ? `${s.isDir ? 'folder' : 'file'}, ${s.size} bytes` : 'does not exist';
}

async function grep(a) {
  need(a, 'path', 'pattern');
  const max = searchMax(a.max_results);
  const args = { path: a.path, pattern: a.pattern, regex: !!a.regex, ignoreCase: !!a.ignore_case, maxResults: max };
  if (a.glob) args.glob = a.glob;
  if (a.context) args.context = Math.min(Math.max(Number(a.context), 0), 5);
  const r = await call('files.grep', args);
  return formatMatches(r, { pattern: a.pattern, regex: !!a.regex, ignoreCase: !!a.ignore_case, max });
}

async function glob(a) {
  const max = globMax(a.max_results);
  return pathsText(await call('files.glob', { path: a.path, pattern: a.pattern, maxResults: max }), max);
}

async function notify({ title, body }) {
  await call('notifications.post', { title: String(title).slice(0, 80), body: String(body).slice(0, 300), id: 'agent-note' });
  return 'Notification shown.';
}

// The whole text of a file, or null when it does not exist.
async function wholeText(path) {
  const at = await call('files.stat', { path }).catch(() => null);
  if (at?.size > MAX_EDIT_BYTES) throw new Error(`${path} is too big to edit (over 5 MB). Nothing was saved.`);
  const page = async (offset, limit) => {
    const r = await call('files.read', { path, offset, limit });
    return { data: text(r.data), truncated: !!r.truncated };
  };
  try { return await readWhole(page); } catch (e) {
    const s = await call('files.stat', { path }).catch(() => null);
    if (s && !s.exists) return null;
    throw e;
  }
}

// What edits save through: the bridge's own exact replace for one exact match, else the whole text once.
const homeIO = {
  read: wholeText,
  write: (path, content) => call('files.write', { path, content }),
  exact: (path, oldText, newText, replaceAll) => call('files.edit', { path, oldText, newText, replaceAll }),
};

const SIMPLE = {
  write: async (a) => { need(a, 'path', 'content'); await call('files.write', { path: a.path, content: a.content }); return `Wrote ${a.content.length} characters to ${a.path}.`; },
  append: async (a) => { need(a, 'path', 'content'); await call('files.append', { path: a.path, content: a.content }); return `Appended to ${a.path}.`; },
  mkdir: async (a) => { await call('files.mkdir', { path: a.path }); return `Folder ready: ${a.path}`; },
  move: async (a) => { await call('files.move', { from: a.from, to: a.to }); return `Moved to ${a.to}.`; },
  copy: async (a) => { await call('files.copy', { from: a.from, to: a.to }); return `Copied to ${a.to}.`; },
  rename: async (a) => { await call('files.rename', { path: a.path, name: a.name }); return `Renamed to ${a.name}.`; },
  delete: async (a) => { await call('files.delete', { path: a.path }); return `Deleted ${a.path}.`; },
};

export const EXEC = {
  places, ls, read, stat, grep, glob, notify, web_fetch: webFetch, ...SIMPLE,
  edit: async (a) => {
    need(a, 'path');
    const r = await runEdit(homeIO, a.path, a, 'write');
    return `${editSummary(a.path, r)}.`;
  },
};

/** What the approval card shows: a headline, the paths, and for write, append and edit a diff against the file now. */
export async function preview(name, a, kept) {
  const p = { title: name, paths: [a.path || a.from, a.to].filter(Boolean), rows: null, note: '' };
  if (name === 'write' || name === 'edit' || name === 'append') {
    let before = null;
    try { before = await wholeText(a.path); } catch (e) { if (name === 'edit') throw e; }
    if (name === 'write') p.rows = diffLines(before ?? '', a.content ?? '');
    if (name === 'append') p.rows = diffLines(before ?? '', (before ?? '') + (a.content ?? ''));
    // Throws when the edits do not apply: the card is then never shown, and the model reads the reason.
    if (name === 'edit') p.rows = diffLines(before ?? '', planEditText(before, a.path, a, 'write').text);
    p.note = before === null ? 'New file' : '';
  }
  if (name === 'move' || name === 'copy') p.note = `${a.from} to ${a.to}`;
  if (name === 'rename') p.note = `New name: ${a.name}`;
  if (!kept) p.note = `${p.note ? `${p.note}. ` : ''}This is too big to keep a copy of, so it cannot be undone.`;
  return p;
}
