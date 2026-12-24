// The output limit every tool shares, and the cutting helpers. Like OpenCode: a tool result is at most TOOL_OUT characters,
// cut at a line boundary, and the cut always says how to get the rest (a read offset, a narrower search, a larger
// max_results). Reading files goes in pages: the bridge reads at most PAGE_LINES lines a call.
export const TOOL_OUT = 50000;
export const READ_OUT = TOOL_OUT; // the name the harness imports for read tools
export const NOTE_ROOM = 400; // kept free for the note that says what was cut
const PAGE_LINES = 2000;
const LINE_CHARS = 2000;
const MAX_PAGES = 1000; // 2 million lines: more than any app or note needs
const BODY = TOOL_OUT - NOTE_ROOM;

export const readStart = (n) => Math.max(1, Math.floor(Number(n)) || 1);
export const readLimit = (n) => Math.min(Math.max(Math.floor(Number(n)) || PAGE_LINES, 1), PAGE_LINES);

/** The rows from the top that fit the budget: { rows, cut } where cut counts the rows left out. */
export function fitRows(rows, budget = BODY) {
  const out = [];
  let used = 0;
  for (const r of rows) {
    if (out.length && used + r.length + 1 > budget) break;
    out.push(r);
    used += r.length + 1;
  }
  return { rows: out, cut: rows.length - out.length };
}

/** The rows from the bottom that fit the budget, for a log whose newest entries matter most. { rows, cut } as fitRows. */
export function tailRows(rows, budget = BODY) {
  const out = [];
  let used = 0;
  for (let i = rows.length - 1; i >= 0; i--) {
    const r = rows[i];
    if (out.length && used + r.length + 1 > budget) break;
    out.unshift(r);
    used += r.length + 1;
  }
  return { rows: out, cut: rows.length - out.length };
}

/** A list of rows as one tool result: as many as fit, then a note with how many were left out and what to do. */
export function listed(rows, { what = 'lines', more = '' } = {}) {
  const { rows: shown, cut } = fitRows(rows);
  if (!cut) return shown.join('\n');
  return `${shown.join('\n')}\n[${cut} more ${what} not shown${more ? `. ${more}` : ''}]`;
}

const isHigh = (c) => c >= 0xd800 && c <= 0xdbff;

/** A window of text from character `start`, at most `budget` characters, ending at a line break when one is near. */
export function windowText(s, start = 0, budget = BODY) {
  const from = Math.min(Math.max(start, 0), s.length);
  let end = Math.min(s.length, from + budget);
  if (end < s.length) {
    const nl = s.lastIndexOf('\n', end - 1);
    if (nl >= from) end = nl + 1;
    if (end > from && isHigh(s.charCodeAt(end - 1))) end--; // never split a surrogate pair
  }
  return { text: s.slice(from, end), from, next: end, total: s.length, more: end < s.length };
}

/** The note for a window that stopped short: where the rest starts. '' when the window is the end. */
export function windowNote(w, howTo = 'Call again with that offset to continue.') {
  if (!w.more) return '';
  return `[cut: characters ${w.from + 1}-${w.next} of ${w.total} shown. Continue at offset ${w.next}. ${howTo}]`;
}

/** The text cut to n characters, with the number left out. */
export const clipChars = (s, n) => (s.length > n ? `${s.slice(0, n)} [+${s.length - n} characters]` : s);

/**
 * A window of bytes from `start`, for a file read by byte offset (docs_read). Moves start forward and end back to a UTF-8
 * character boundary, so a multi-byte character is never split; ends at a newline when one is near.
 */
export function byteWindow(bytes, start = 0, budget = BODY) {
  const cont = (b) => b !== undefined && (b & 0xc0) === 0x80;
  let from = Math.min(Math.max(start, 0), bytes.length);
  while (from < bytes.length && cont(bytes[from])) from++;
  let end = Math.min(bytes.length, from + budget);
  if (end < bytes.length) {
    const nl = bytes.lastIndexOf(10, end - 1);
    if (nl >= from) end = nl + 1;
    else while (end > from && cont(bytes[end])) end--;
  }
  return { bytes: bytes.subarray(from, end), from, next: end, total: bytes.length, more: end < bytes.length };
}

/**
 * Renders one page of a file. `page` is { data (string), truncated, totalLines }, read from line `start`. `tail` is put
 * in the footer after the line count, e.g. ', staged version'.
 */
export function formatPage(page, start, tail = '') {
  const lines = String(page.data ?? '').split('\n');
  if (lines.at(-1) === '') lines.pop();
  const total = page.totalLines ?? (page.truncated ? null : start - 1 + lines.length);
  if (!lines.length) return `(no lines from offset ${start}${total != null ? `: the file has ${total} lines` : ''})`;
  const rows = lines.map((raw, i) => {
    const body = raw.length > LINE_CHARS ? `${raw.slice(0, LINE_CHARS)} [line cut: ${raw.length - LINE_CHARS} more characters]` : raw;
    return `${String(start + i).padStart(5)}  ${body}`;
  });
  const { rows: shown } = fitRows(rows);
  const next = start + shown.length;
  const more = shown.length < rows.length || page.truncated;
  const foot = more
    ? `[lines ${start}-${next - 1} of ${total ?? '?'} shown. Read again with offset ${next} to continue.]`
    : `(${total ?? next - 1} lines in the file${tail})`;
  return `${shown.join('\n')}\n${foot}`;
}

/**
 * The whole text of a file, from pages. `page(offset, limit)` resolves { data, truncated }. A page that does not end in a
 * newline gets one added when more follows, so pages join into the exact file text.
 */
export async function readWhole(page) {
  let out = '';
  let offset = 1;
  for (let n = 0; n < MAX_PAGES; n++) {
    const p = await page(offset, PAGE_LINES);
    const data = String(p.data ?? '');
    out += data;
    if (!p.truncated) return out;
    // A short answer with more to come would save a partial file, so it is an error.
    if (!data) throw new Error('The file could not be read in full, so nothing was saved.');
    if (!data.endsWith('\n')) out += '\n';
    offset += data.split('\n').length - (data.endsWith('\n') ? 1 : 0);
  }
  throw new Error('The file is too long to edit here (over 2 million lines).');
}
