// Files names and sizes: what the list and the prompts show, and which new names are allowed.
const UNITS = ['B', 'KB', 'MB', 'GB', 'TB'];

export function sizeText(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return 'File';
  let n = bytes;
  let unit = 0;
  while (n >= 999.5 && unit < UNITS.length - 1) { n /= 1000; unit++; }
  return `${unit && n < 9.95 ? n.toFixed(1) : Math.round(n)} ${UNITS[unit]}`;
}

/** Folders first, then by name the way people count: 2 before 10. */
export const sorted = (rows) => rows.slice().sort((a, b) => Number(!!b.isDir) - Number(!!a.isDir) || a.name.localeCompare(b.name, undefined, { numeric: true }));

export const join = (folder, name) => (folder ? `${folder.replace(/\/$/, '')}/${name}` : name);

/** Why `name` cannot be used in a folder holding `rows`, or '' when it can. `own` is the file's present name. */
export function problem(name, rows, own) {
  if (!name || name === '.' || name === '..') return 'Type a name';
  if (/[/\\]/.test(name)) return 'A name cannot contain a slash';
  // The phone's storage treats a.txt and A.txt as one file, and a copy or rename onto it would replace it.
  const same = (a, b) => a.toLowerCase() === b.toLowerCase();
  return rows.some((r) => same(r.name, name) && !(own && same(own, name))) ? `“${name}” already exists here` : '';
}

/** A free name for a copy: "Report (copy).pdf", then "Report (copy 2).pdf". */
export function copyName(name, rows) {
  const dot = name.lastIndexOf('.');
  const [base, ext] = dot > 0 ? [name.slice(0, dot), name.slice(dot)] : [name, ''];
  for (let i = 1; ; i++) {
    const next = `${base} (copy${i > 1 ? ` ${i}` : ''})${ext}`;
    if (!problem(next, rows)) return next;
  }
}

export function iconOf(r) {
  if (r.isDir) return 'folder';
  const ext = r.name.slice(r.name.lastIndexOf('.') + 1).toLowerCase();
  if (/^(jpe?g|png|gif|webp|heic|svg|bmp)$/.test(ext)) return 'image';
  if (/^(mp4|mkv|webm|mov|avi|3gp)$/.test(ext)) return 'video';
  return /^(mp3|m4a|ogg|wav|flac|opus)$/.test(ext) ? 'music' : 'file';
}
