// Catches a turn that keeps re-running one tool call whose answer does not change (app_verify after edits that do not
// touch the finding, say). A call is the tool name plus its arguments; a repeat is the same call returning the same
// result as the last time it ran in this turn. Calls in between do not reset it, because they did not change the answer.
// The 2nd identical result gets a note so the model sees retrying is pointless; the 4th ends the turn.
// Port of the built-in agent's RepeatGuard.kt.
const norm = (args) => String(args || '').replace(/\s+/g, '') || '{}';

export class RepeatGuard {
  constructor(noteAt = 2, stopAt = 4) {
    this.noteAt = noteAt;
    this.stopAt = stopAt;
    this.seen = new Map();
  }

  /** { note?, stop? } for this call's result. */
  check(name, args, result) {
    const key = `${name}\0${norm(args)}`;
    const prev = this.seen.get(key);
    const times = prev && prev.result === result ? prev.times + 1 : 1;
    this.seen.set(key, { result, times });
    if (times >= this.stopAt) return { stop: `I stopped: \`${name}\` gave the same result ${times} times in a row, so retrying would not help. The findings above are still open; tell me how to continue.` };
    if (times >= this.noteAt && name === 'app_write') return { note: `note: this is the same file you wrote before, character for character, so nothing changed (${times} times now). What is wrong is still in it, and may be well above the line an error names. Read the file from the top, or write that part differently.` };
    if (times >= this.noteAt) return { note: `note: ${name} returned exactly this result ${times} times in a row this turn; calling it again will not change it. If your edits are not changing a finding, the cause is not in the code you edited (it may be in the runtime or the launcher): stop retrying, make a different change, or tell the user what still fails.` };
    return {};
  }
}
