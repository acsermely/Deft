// The edit and app_edit tools, without the bridge: the caller passes the file access as `io`, so the same code runs for
// the user's files and for an app's staged files, and tests can pass a fake. One call saves once: all its edits are
// checked in memory first, so a failing edit saves nothing.
import { applyEdits, TIER_NAMES } from './edit-match.js?v=38';

const MAX_EDITS = 50;

/** The edits of one call: the top-level old_text/new_text (if given) first, then each of `edits`. */
export function editList(a) {
  const list = [];
  if (a.old_text !== undefined || a.new_text !== undefined) {
    list.push({ old_text: a.old_text, new_text: a.new_text, replace_all: !!a.replace_all });
  }
  if (a.edits !== undefined) {
    if (!Array.isArray(a.edits) || !a.edits.length) throw new Error('edits must be a non-empty list of { old_text, new_text, replace_all }.');
    for (const e of a.edits) list.push({ old_text: e?.old_text, new_text: e?.new_text, replace_all: !!e?.replace_all });
  }
  if (!list.length) throw new Error('Missing argument: old_text and new_text (or edits).');
  if (list.length > MAX_EDITS) throw new Error(`Too many edits in one call (${list.length}, at most ${MAX_EDITS}). Split them over two calls.`);
  list.forEach((e, i) => {
    const which = list.length > 1 ? `edit ${i + 1}: ` : '';
    if (typeof e.old_text !== 'string') throw new Error(`${which}Missing argument: old_text`);
    if (typeof e.new_text !== 'string') throw new Error(`${which}Missing argument: new_text`);
  });
  return list;
}

/** The new text of a file, from its current text. Throws when the edits do not apply; saves nothing. */
export function planEditText(before, path, a, writeTool) {
  const edits = editList(a);
  if (before === null) throw new Error(`${path} does not exist. To create a file, use ${writeTool}.`);
  const { text, results } = applyEdits(before, edits, { path, writeTool });
  return { before, edits, text, results };
}

/**
 * Applies the edits and saves once. io: { read(path) -> text | null, write(path, text), exact?(path, oldText, newText,
 * replaceAll) } where exact is the bridge's own single replace, used for one exact match so the bridge's edit path is kept.
 */
export async function runEdit(io, path, a, writeTool) {
  const plan = planEditText(await io.read(path), path, a, writeTool);
  const { edits, results } = plan;
  if (edits.length === 1 && results[0].tier === 0 && io.exact) {
    await io.exact(path, edits[0].old_text, edits[0].new_text, edits[0].replace_all);
  } else {
    await io.write(path, plan.text);
  }
  return { replacements: results.reduce((n, r) => n + r.count, 0), edits: edits.length, tiers: results.map((r) => r.tier) };
}

/** The sentence the model reads back, without its final full stop. */
export function editSummary(path, r) {
  const loose = [...new Set(r.tiers.filter((t) => t > 0))].map((t) => TIER_NAMES[t]);
  const many = r.edits > 1 ? ` with ${r.edits} edits` : '';
  const how = loose.length ? ` (matched ${loose.join(', ')}; the rest of the file was left as it was)` : '';
  return `Replaced ${r.replacements} occurrence(s) in ${path}${many}${how}`;
}
