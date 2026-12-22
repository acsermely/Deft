// Notices a model that got stuck writing the same thing over and over. Left alone it goes on until the length limit, and
// the user watches one line fill the screen. harness.js then drops the reply and asks again.
const WINDOW = 12000;
const SEED = 40;
const MIN = 800;
const LINES = 40;
// Data repeats by nature: the equal rows of a game map, a list of positions. A piece without words needs much more of it.
const MIN_DATA = 6000;
const WORDS = /\p{L}{2,} \p{L}{2,}/u;
const SENTENCE = /\p{L}{2,} \p{L}{2,} \p{L}{2,}/u;

/** The end of `text` is one piece written four times or more, exactly alike. */
function repeats(text) {
  const t = text.slice(-WINDOW);
  if (t.length < MIN) return false;
  const seed = t.slice(-SEED);
  const before = t.lastIndexOf(seed, t.length - SEED - 1);
  if (before < 0) return false;
  const period = t.length - SEED - before;
  let same = 0;
  for (let i = t.length - 1; i >= period && t[i] === t[i - period]; i--) same++;
  return same >= Math.max(period * 3, WORDS.test(t.slice(-Math.max(period, SEED))) ? MIN : MIN_DATA);
}

/** The last lines are sentences that differ in their numbers at most ("Step 41: check line 90", "Step 42: check line 90"). */
function sameLines(text) {
  const lines = text.slice(-WINDOW).split('\n').slice(0, -1).map((l) => l.trim().replace(/\d+/g, '#')).filter(Boolean).slice(-LINES);
  const kinds = [...new Set(lines)];
  return lines.length === LINES && kinds.length <= 2 && kinds.every((l) => SENTENCE.test(l));
}

/** Feed it what streams in: true once the text repeats itself. Thinking is also checked for lines that only count up; an answer may hold such a list. */
export class LoopGuard {
  constructor(thinking) {
    this.thinking = thinking;
    this.text = '';
    this.at = 0;
  }

  add(piece) {
    this.text += piece;
    if (this.text.length - this.at < 200) return false;
    this.at = this.text.length;
    return repeats(this.text) || (this.thinking && sameLines(this.text));
  }
}
