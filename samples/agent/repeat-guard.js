// Catches a turn that keeps re-running one tool call whose answer does not change (app_verify after edits that do not
// touch the finding, say), and a turn that keeps switching a file between the same versions. A call is the tool name plus
// its arguments; a repeat is the same call returning the same result as the last time it ran in this turn. Reads in between
// do not reset it, because they did not change the answer. A successful change does reset what it touched: a remembered
// write, edit or delete of a path counts as a repeat only while nothing else changed that path since, and a passing check
// counts again. (A folder counts as touching the files in it.)
// Writing the same full content to a path again and again with other changes in between is counted apart, because the file
// keeps going back to a version it had: a note from the 5th time, and the turn ends at the 8th.
// The 2nd identical result gets a note so the model sees retrying is pointless; the 4th ends the turn.
// Port of the built-in agent's RepeatGuard.kt.
const norm = (args) => String(args || '').replace(/\s+/g, '') || '{}';

const CHANGES = new Set(['app_write', 'app_edit', 'app_delete', 'write', 'edit', 'append', 'mkdir', 'move', 'copy', 'rename', 'delete']);
const CHECKS = new Set(['app_verify', 'app_lint']);
// The writes whose whole content is compared: the same content written to the same path again is a version going back.
const WHOLE = new Set(['write', 'app_write']);
const SWITCH_NOTE = 5;
const SWITCH_STOP = 8;

const parse = (raw) => { try { const a = JSON.parse(raw || '{}'); return a && typeof a === 'object' ? a : {}; } catch (e) { return {}; } };
const clean = (p) => String(p ?? '').trim().replace(/^\.?\/+/, '').replace(/\/+$/, '');
const sibling = (p, name) => { const i = p.lastIndexOf('/'); return i < 0 ? name : `${p.slice(0, i)}/${name}`; };

/** The paths a change touches: its own, both ends of a move or copy, and the new name of a rename. */
function pathsOf(name, raw) {
  const a = parse(raw);
  let list = [a.path];
  if (name === 'move' || name === 'copy') list = [a.from, a.to];
  else if (name === 'rename') list = [a.path, a.path && a.name ? sibling(clean(a.path), clean(a.name)) : ''];
  return list.map(clean).filter(Boolean);
}

// The same path, or one folder that holds the other.
const touches = (p, q) => p === q || p.startsWith(`${q}/`) || q.startsWith(`${p}/`);

export class RepeatGuard {
  constructor(noteAt = 2, stopAt = 4) {
    this.noteAt = noteAt;
    this.stopAt = stopAt;
    this.seen = new Map(); // name + args -> { result, times, paths }
    this.wrote = new Map(); // path + full content -> how many times this turn
  }

  /**
   * After a successful change with these args: what else was remembered about the paths it touched is forgotten, since the
   * file is no longer what that remembered call saw. Reads and passing checks go, as they always did after a change.
   */
  changed(name, raw) {
    const self = `${name}\0${norm(raw)}`;
    const paths = pathsOf(name, raw);
    for (const [key, e] of this.seen) {
      if (key === self) continue;
      const n = key.slice(0, key.indexOf('\0'));
      if (CHANGES.has(n)) {
        if (e.paths.some((p) => paths.some((q) => touches(p, q)))) this.seen.delete(key);
        continue;
      }
      if (CHECKS.has(n) && !/^(PASS|Lint clean)/.test(e.result)) continue; // a check that still fails is still a repeat
      this.seen.delete(key);
    }
  }

  /** After a compaction: the model no longer sees what it read, so it may read all of it again. */
  reset() { this.seen.clear(); }

  /** Counts a successful whole-file write of this content to this path in this turn: { times, path }, or null for other calls. */
  wroteAgain(name, raw) {
    const a = parse(raw);
    const path = clean(a.path);
    if (!WHOLE.has(name) || !path || typeof a.content !== 'string') return null;
    const key = `${path}\0${a.content}`;
    const times = (this.wrote.get(key) || 0) + 1;
    this.wrote.set(key, times);
    return { times, path };
  }

  /** { note?, stop? } for this call's result. `ok` is false for a call that failed (nothing was written). */
  check(name, raw, result, ok = true) {
    const key = `${name}\0${norm(raw)}`;
    const prev = this.seen.get(key);
    const times = prev && prev.result === result ? prev.times + 1 : 1;
    this.seen.set(key, { result, times, paths: pathsOf(name, raw) });
    const back = ok ? this.wroteAgain(name, raw) : null;
    if (back && back.times >= SWITCH_STOP) return { stop: `I stopped: \`${name}\` wrote the same content to ${back.path} ${back.times} times in this turn, and other changes went in between, so the file keeps switching between the same versions. Tell me which version is right.` };
    if (times >= this.stopAt) return { stop: `I stopped: \`${name}\` gave the same result ${times} times in a row, so retrying would not help. The findings above are still open; tell me how to continue.` };
    if (back && back.times >= SWITCH_NOTE) return { note: `note: you have written this exact content to ${back.path} ${back.times} times in this turn. Other changes went in between, so the file keeps going back to a version it had. Stop switching: decide which version is right and make one change that fixes the problem.` };
    if (times >= this.noteAt && name === 'app_write') return { note: `note: this is the same file you wrote before, character for character, so nothing changed (${times} times now). What is wrong is still in it, and may be well above the line an error names. Read the file from the top, or write that part differently.` };
    if (times >= this.noteAt) return { note: `note: ${name} returned exactly this result ${times} times in a row this turn; calling it again will not change it. If your edits are not changing a finding, the cause is not in the code you edited (it may be in the runtime or the launcher): stop retrying, make a different change, or tell the user what still fails.` };
    return {};
  }
}
