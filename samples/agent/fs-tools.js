// Tool executors: each takes the model's arguments, makes bridge calls and returns text for the model.
// Errors are thrown with the bridge's message; the harness turns them into a tool result the model can react to.
import { call, supports } from '/_barebone/v1/bridge.js';
import { webFetch } from './web.js?v=35';
import { diffLines } from './diff.js?v=35';

const dec = new TextDecoder();
const MAX_OUT = 14000;
const text = (v) => (typeof v === 'string' ? v : v ? dec.decode(v) : '');
const need = (a, ...names) => { for (const n of names) if (typeof a[n] !== 'string') throw new Error(`Missing argument: ${n}`); };
export const clip = (s, n = MAX_OUT) => (s.length > n ? `${s.slice(0, n)}\n[cut: ${s.length - n} more characters]` : s);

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
  const lines = rows.slice(0, 300).map((r) => `${r.isDir ? 'dir ' : 'file'} ${r.path}${r.isDir ? '' : `  ${r.size} B`}`);
  return lines.join('\n') + (rows.length > 300 ? `\n[${rows.length - 300} more entries]` : '');
}

async function read({ path, offset, limit }) {
  need({ path }, 'path');
  const start = Math.max(1, Math.floor(Number(offset) || 1));
  const r = await call('files.read', { path, offset: start, limit: Math.min(Math.max(Math.floor(Number(limit) || 400), 1), 2000) });
  const lines = text(r.data).split('\n');
  if (lines.at(-1) === '') lines.pop();
  const body = lines.map((l, i) => `${String(start + i).padStart(5)}  ${l.length > 600 ? `${l.slice(0, 600)}…` : l}`).join('\n');
  const tail = r.truncated ? `\n[more lines follow: call read again with offset ${start + lines.length}]` : '';
  return clip(`${body}${tail}\n(${r.totalLines ?? lines.length} lines in the file, type ${r.mime || 'text'})`);
}

async function stat({ path }) {
  const s = await call('files.stat', { path });
  return s.exists ? `${s.isDir ? 'folder' : 'file'}, ${s.size} bytes` : 'does not exist';
}

async function grep(a) {
  const args = { path: a.path, pattern: a.pattern, regex: !!a.regex, ignoreCase: !!a.ignore_case, maxResults: Math.min(Number(a.max_results) || 60, 200) };
  if (a.glob) args.glob = a.glob;
  if (a.context) args.context = Math.min(Math.max(Number(a.context), 0), 5);
  const r = await call('files.grep', args);
  if (!r.matches.length) return 'No matches.';
  const out = r.matches.map((m) => [...(m.before || []).map((t) => `${m.path}-${m.line - (m.before.length)}-  ${t}`), `${m.path}:${m.line}: ${m.text}`, ...(m.after || []).map((t) => `${m.path}-  ${t}`)].join('\n'));
  return clip(out.join('\n') + (r.truncated ? '\n[more matches exist; narrow the search]' : ''));
}

async function glob(a) {
  const r = await call('files.glob', { path: a.path, pattern: a.pattern, maxResults: Math.min(Number(a.max_results) || 100, 500) });
  if (!r.paths.length) return 'No files match.';
  return clip(r.paths.join('\n') + (r.truncated ? '\n[more files match]' : ''));
}

async function notify({ title, body }) {
  await call('notifications.post', { title: String(title).slice(0, 80), body: String(body).slice(0, 300), id: 'agent-note' });
  return 'Notification shown.';
}

const SIMPLE = {
  write: async (a) => { need(a, 'path', 'content'); await call('files.write', { path: a.path, content: a.content }); return `Wrote ${a.content.length} characters to ${a.path}.`; },
  edit: async (a) => { need(a, 'path', 'old_text', 'new_text'); const r = await call('files.edit', { path: a.path, oldText: a.old_text, newText: a.new_text, replaceAll: !!a.replace_all }); return `Replaced ${r.replacements} occurrence(s) in ${a.path}.`; },
  append: async (a) => { need(a, 'path', 'content'); await call('files.append', { path: a.path, content: a.content }); return `Appended to ${a.path}.`; },
  mkdir: async (a) => { await call('files.mkdir', { path: a.path }); return `Folder ready: ${a.path}`; },
  move: async (a) => { await call('files.move', { from: a.from, to: a.to }); return `Moved to ${a.to}.`; },
  copy: async (a) => { await call('files.copy', { from: a.from, to: a.to }); return `Copied to ${a.to}.`; },
  rename: async (a) => { await call('files.rename', { path: a.path, name: a.name }); return `Renamed to ${a.name}.`; },
  delete: async (a) => { await call('files.delete', { path: a.path }); return `Deleted ${a.path}.`; },
};

export const EXEC = { places, ls, read, stat, grep, glob, notify, web_fetch: webFetch, ...SIMPLE };

/** What the approval card shows: a headline, the paths, and for write and edit a diff against the file now. */
export async function preview(name, a, kept) {
  const p = { title: name, paths: [a.path || a.from, a.to].filter(Boolean), rows: null, note: '' };
  if (name === 'write' || name === 'edit' || name === 'append') {
    let before = null;
    try { before = text((await call('files.read', { path: a.path })).data); } catch (e) { /* a new file */ }
    if (name === 'write') p.rows = diffLines(before ?? '', a.content ?? '');
    if (name === 'append') p.rows = diffLines(before ?? '', (before ?? '') + (a.content ?? ''));
    if (name === 'edit') p.rows = before === null ? [{ k: '-', t: a.old_text }, { k: '+', t: a.new_text }] : diffLines(before, a.replace_all ? before.split(a.old_text).join(a.new_text) : before.replace(a.old_text, () => a.new_text));
    p.note = before === null ? 'New file' : '';
  }
  if (name === 'move' || name === 'copy') p.note = `${a.from} to ${a.to}`;
  if (name === 'rename') p.note = `New name: ${a.name}`;
  if (!kept) p.note = `${p.note ? `${p.note}. ` : ''}This is too big to keep a copy of, so it cannot be undone.`;
  return p;
}
