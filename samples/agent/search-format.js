// grep and glob output: each match with its context lines, long lines cut around the match, and a note whenever results
// were left out. Limits as OpenCode: 100 results by default, lines cut at 2000 characters, the whole result at TOOL_OUT.
// The launcher caps what it returns: Android grep 2000 and glob 5000 (desktop 1000 for both); each matched line is kept to
// its first 500 characters by the Android bridge.
import { TOOL_OUT, NOTE_ROOM, fitRows } from './read-page.js?v=39';

export const SEARCH_OUT = TOOL_OUT; // the name the harness imports for grep tools
export const SEARCH_DEFAULT = 100;
export const SEARCH_MAX = 2000;
export const GLOB_MAX = 5000;
const WIDTH = 2000;

const clamp = (n, def, max) => Math.min(Math.max(Math.floor(Number(n)) || def, 1), max);
export const searchMax = (n) => clamp(n, SEARCH_DEFAULT, SEARCH_MAX);
export const globMax = (n) => clamp(n, SEARCH_DEFAULT, GLOB_MAX);

/** A line of at most WIDTH characters, kept around the first match of the pattern (or its start when none is found). */
export function cutAround(text, pattern, { regex = false, ignoreCase = false } = {}) {
  if (text.length <= WIDTH) return text;
  let at = -1;
  try {
    if (regex) {
      const m = new RegExp(pattern, ignoreCase ? 'i' : '').exec(text);
      at = m ? m.index : -1;
    } else {
      at = ignoreCase ? text.toLowerCase().indexOf(String(pattern).toLowerCase()) : text.indexOf(pattern);
    }
  } catch (e) { at = -1; }
  const start = Math.max(0, (at < 0 ? 0 : at) - Math.floor(WIDTH / 3));
  const end = Math.min(text.length, start + WIDTH);
  return `${start ? '…' : ''}${text.slice(start, end)}${end < text.length ? '…' : ''}`;
}

const clipLine = (t) => (t.length > WIDTH ? `${t.slice(0, WIDTH)}…` : t);

/**
 * The note after a list the launcher cut short. `returned` is what came back (the launcher may return less than asked),
 * `max` what was asked, `cap` the most the launcher gives.
 */
export function resultsNote(returned, max, cap, what = 'results') {
  if (returned < max) return `[${what} stopped at ${returned}: more exist. Narrow the pattern, path or glob.]`;
  return max < cap
    ? `[${what} stopped at ${returned}: more exist. Narrow the pattern, path or glob, or set max_results up to ${cap}.]`
    : `[${what} stopped at ${returned}: more exist. Narrow the pattern, path or glob.]`;
}

/** r = { matches: [{ path, line, text, before?, after? }], truncated }. */
export function formatMatches(r, { pattern, regex = false, ignoreCase = false, max = SEARCH_DEFAULT } = {}) {
  const matches = r.matches || [];
  if (!matches.length) return 'No matches.';
  const opts = { regex, ignoreCase };
  // Whole matches only: a match with its context lines is one block, so the output stops between blocks.
  const blocks = matches.map((m) => {
    const before = m.before || [];
    const after = m.after || [];
    return [
      ...before.map((t, k) => `${m.path}-${m.line - before.length + k}-  ${clipLine(t)}`),
      `${m.path}:${m.line}: ${cutAround(m.text, pattern, opts)}`,
      ...after.map((t, k) => `${m.path}-${m.line + 1 + k}-  ${clipLine(t)}`),
    ];
  });
  const rows = [];
  let shown = 0;
  let used = 0;
  for (const block of blocks) {
    const size = block.reduce((n, row) => n + row.length + 1, 0);
    if (shown && used + size > TOOL_OUT - NOTE_ROOM) break;
    rows.push(...block);
    used += size;
    shown++;
  }
  const notes = [];
  if (shown < matches.length) {
    notes.push(`[output cut after ${shown} of ${matches.length} matches (the output limit is ${TOOL_OUT} characters). Narrow the search with path or glob.]`);
  } else if (r.truncated) {
    notes.push(resultsNote(matches.length, max, SEARCH_MAX, 'matches'));
  }
  return [rows.join('\n'), ...notes].join('\n');
}

/** The glob answer: the paths as they come, as many as fit, and the note when the launcher stopped short. */
export function pathsText(r, max) {
  const paths = r.paths || [];
  if (!paths.length) return 'No files match.';
  const { rows, cut } = fitRows(paths);
  const notes = [];
  if (cut) notes.push(`[${cut} more paths not shown (the output limit is ${TOOL_OUT} characters). Narrow the pattern or path.]`);
  else if (r.truncated) notes.push(resultsNote(paths.length, max, GLOB_MAX, 'files'));
  return [rows.join('\n'), ...notes].join('\n');
}
