// Finds the text an edit means in a file. Four tiers, tried in order; the first tier that matches at all decides:
//   0 exact; 1 normalised (CRLF, smart quotes, dashes, unusual spaces); 2 whole lines ignoring trailing spaces;
//   3 whole lines ignoring one uniform indentation difference (new_text is re-indented by that difference).
// A tier that matches more than once is an error unless replace_all, so a looser tier never guesses between places.
// Every range is an offset into the ORIGINAL text, so bytes outside the match, CRLF line endings and the final newline stay.
import { similarity } from './similar.js?v=39';

export const TIER_NAMES = ['exact', 'normalised', 'trailing spaces', 'indentation'];
const LINE_CHARS = 200;

const SPACES = '\u00a0\u1680\u202f\u205f\u3000';
const DASHES = '\u2010\u2011\u2012\u2013\u2014\u2212';
const SINGLE = '\u2018\u2019\u201a\u201b\u2032';
const DOUBLE = '\u201c\u201d\u201e\u201f\u2033';
const fold = (ch) => {
  if (ch >= '\u2000' && ch <= '\u200a') return ' ';
  if (SPACES.includes(ch)) return ' ';
  if (DASHES.includes(ch)) return '-';
  if (SINGLE.includes(ch)) return "'";
  if (DOUBLE.includes(ch)) return '"';
  return ch;
};

// The folded text. For each folded character: where its original characters start and end. A \n that follows a \r
// stands for both, so it starts at the \r.
function folded(text) {
  const norm = [];
  const starts = [];
  const ends = [];
  for (let i = 0; i < text.length; i++) {
    if (text[i] === '\r' && text[i + 1] === '\n') continue;
    norm.push(fold(text[i]));
    starts.push(text[i] === '\n' && text[i - 1] === '\r' ? i - 1 : i);
    ends.push(i + 1);
  }
  return { norm: norm.join(''), starts, ends };
}

function indexesOf(hay, needle) {
  const out = [];
  for (let i = hay.indexOf(needle); i >= 0; i = hay.indexOf(needle, i + needle.length)) out.push(i);
  return out;
}

// Each line: content [start, end) without its terminator, and next = where the following line starts.
function lineSpans(text) {
  const lines = [];
  let start = 0;
  for (;;) {
    const nl = text.indexOf('\n', start);
    const end = nl < 0 ? text.length : nl;
    const cut = nl >= 0 && end > start && text[end - 1] === '\r' ? end - 1 : end;
    lines.push({ start, end: cut, next: nl < 0 ? text.length : nl + 1 });
    if (nl < 0) return lines;
    start = nl + 1;
  }
}

function oldLines(oldText) {
  const endsNl = oldText.endsWith('\n');
  const body = endsNl ? oldText.slice(0, -1) : oldText;
  return { lines: body.split('\n').map((l) => l.replace(/\r$/, '')), endsNl };
}

// Keeps the match's line ending style and the shape of new_text: a whole-line match ends with a newline, a part-line one does not.
function fitNewText(newText, endsNl, crlf) {
  let t = newText;
  if (endsNl && t !== '' && !t.endsWith('\n')) t += '\n';
  if (!endsNl && t.endsWith('\n')) t = t.slice(0, -1);
  return crlf ? t.replace(/\r?\n/g, '\r\n') : t;
}

// Same leading and trailing text, with the indentation of every non-blank line differing by one prefix. Returns that
// difference { kind: 'add' | 'remove', prefix }, or null when the lines do not fit that pattern.
function indentDelta(content, from, ol) {
  let delta = null;
  for (let j = 0; j < ol.length; j++) {
    const f = content[from + j];
    const o = ol[j];
    if (!f.trim() || !o.trim()) {
      if (f.trim() || o.trim()) return null;
      continue;
    }
    const fi = f.length - f.trimStart().length;
    const oi = o.length - o.trimStart().length;
    if (f.slice(fi).trimEnd() !== o.slice(oi).trimEnd()) return null;
    let d = null;
    if (fi > oi && f.slice(fi - oi, fi) === o.slice(0, oi)) d = { kind: 'add', prefix: f.slice(0, fi - oi) };
    else if (fi < oi && o.slice(oi - fi, oi) === f.slice(0, fi)) d = { kind: 'remove', prefix: o.slice(0, oi - fi) };
    else return null;
    if (!delta) delta = d;
    else if (delta.kind !== d.kind || delta.prefix !== d.prefix) return null;
  }
  return delta;
}

const reindent = (text, delta) => text.split('\n').map((l) => {
  if (!l.trim()) return l;
  if (delta.kind === 'add') return delta.prefix + l;
  return l.startsWith(delta.prefix) ? l.slice(delta.prefix.length) : l;
}).join('\n');

function exactRanges(text, oldText, newText) {
  return indexesOf(text, oldText).map((s) => ({ start: s, end: s + oldText.length, text: newText }));
}

function foldedRanges(text, oldText, newText) {
  const a = folded(text);
  const needle = folded(oldText).norm;
  return indexesOf(a.norm, needle).map((s) => {
    const start = a.starts[s];
    const end = a.ends[s + needle.length - 1];
    return { start, end, text: text.slice(start, end).includes('\r\n') ? newText.replace(/\r?\n/g, '\r\n') : newText };
  });
}

function lineRanges(text, oldText, newText, mode) {
  const { lines: ol, endsNl } = oldLines(oldText);
  const spans = lineSpans(text);
  const content = spans.map((s) => text.slice(s.start, s.end));
  const out = [];
  let free = 0; // the first line a match may start on: matches do not overlap
  for (let i = 0; i + ol.length <= spans.length; i++) {
    if (i < free) continue;
    let delta = null;
    if (mode === 'trim') {
      if (!ol.every((o, j) => content[i + j].trimEnd() === o.trimEnd())) continue;
    } else {
      delta = indentDelta(content, i, ol);
      if (!delta) continue;
    }
    const last = spans[i + ol.length - 1];
    const start = spans[i].start;
    const end = endsNl ? last.next : last.end;
    const segment = text.slice(start, end);
    const crlf = segment.includes('\r\n');
    let t = fitNewText(newText, endsNl, crlf);
    if (delta) t = reindent(t, delta);
    out.push({ start, end, text: t });
    free = i + ol.length;
  }
  return out;
}

// The first tier with any match: { tier, ranges }, or tier -1 when nothing matches.
function locate(text, oldText, newText) {
  const tiers = [
    () => exactRanges(text, oldText, newText),
    () => foldedRanges(text, oldText, newText),
    () => lineRanges(text, oldText, newText, 'trim'),
    () => lineRanges(text, oldText, newText, 'indent'),
  ];
  for (let t = 0; t < tiers.length; t++) {
    const ranges = tiers[t]();
    if (ranges.length) return { tier: t, ranges };
  }
  return { tier: -1, ranges: [] };
}

function lineNumbers(text, starts) {
  const out = [];
  let line = 1;
  let pos = 0;
  for (const s of starts) {
    line += text.slice(pos, s).split('\n').length - 1;
    pos = s;
    out.push(line);
  }
  return out;
}

const trunc = (s) => (s.length > LINE_CHARS ? `${s.slice(0, LINE_CHARS)}…` : s);

/** Up to 12 lines of the file that look most like old_text (its longest line), with line numbers. */
export function closestLines(text, oldText, max = 12) {
  const probe = oldText.split('\n').map((s) => s.trim()).filter(Boolean).sort((a, b) => b.length - a.length)[0];
  if (!probe) return [];
  const scored = [];
  text.split('\n').forEach((raw, i) => {
    const line = raw.replace(/\r$/, '');
    if (!line.trim()) return;
    const score = similarity(probe, line.trim());
    if (score >= 0.3) scored.push({ i, score, line });
  });
  return scored.sort((a, b) => b.score - a.score || a.i - b.i).slice(0, max).sort((a, b) => a.i - b.i)
    .map((x) => `  ${x.i + 1}| ${trunc(x.line)}`);
}

function notFound(text, oldText, newText) {
  const parts = ['old_text was not found.'];
  if (newText.trim() && text.includes(newText)) parts.push('new_text is already in the file, this edit may already be applied.');
  const near = closestLines(text, oldText);
  if (near.length) parts.push(`Closest lines:\n${near.join('\n')}`);
  parts.push('Copy old_text exactly from the read output, without the line numbers.');
  return parts.join('\n');
}

/** Applies one edit to a text. Throws an Error whose message says what to change; never guesses between matches. */
export function applyOne(text, edit, { writeTool = 'write' } = {}) {
  const oldText = edit.old_text;
  const newText = edit.new_text;
  if (oldText === '') throw new Error(`old_text is empty. To write the whole file, use ${writeTool}.`);
  if (oldText === newText) throw new Error('old_text and new_text are the same, so there is nothing to change.');
  const { tier, ranges } = locate(text, oldText, newText);
  if (!ranges.length) throw new Error(notFound(text, oldText, newText));
  if (ranges.length > 1 && !edit.replace_all) {
    const lines = lineNumbers(text, ranges.map((r) => r.start));
    const shown = lines.slice(0, 10).join(', ');
    throw new Error(`old_text was found ${ranges.length} times, at lines ${shown}${lines.length > 10 ? ', ...' : ''}. Add more of the lines around the one you mean so old_text is unique, or set replace_all to change all of them.`);
  }
  let out = '';
  let pos = 0;
  for (const r of ranges) {
    out += text.slice(pos, r.start) + r.text;
    pos = r.end;
  }
  return { text: out + text.slice(pos), tier, count: ranges.length };
}

/**
 * Applies the edits in order, each to the result of the one before. Nothing is saved here: the caller saves the returned
 * text once, so a failed edit leaves the file as it was. Errors name the path, and the edit when there are several.
 */
export function applyEdits(text, edits, { path = 'file', writeTool = 'write' } = {}) {
  let cur = text;
  const results = [];
  edits.forEach((edit, i) => {
    try {
      const r = applyOne(cur, edit, { writeTool });
      cur = r.text;
      results.push({ tier: r.tier, count: r.count });
    } catch (e) {
      const which = edits.length > 1 ? `edit ${i + 1} of ${edits.length} failed, so nothing was saved: ` : '';
      throw new Error(`${path}: ${which}${e.message}`);
    }
  });
  return { text: cur, results };
}
