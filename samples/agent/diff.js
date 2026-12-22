// A small line diff for the approval cards: what a write or edit changes, as rows of { k: '+' | '-' | ' ' | '…', t }.
// Longest common subsequence on the lines between the equal start and end. The user approves by what is shown here, so
// whatever is left out is counted in a '…' row, never dropped silently.
const MAX_CELLS = 4_000_000; // lines before x lines after: two changes at either end of a 2000-line file still compare
const MAX_ROWS = 1000;

export function diffLines(before, after) {
  const a = before === '' ? [] : before.split('\n');
  const b = after === '' ? [] : after.split('\n');
  let head = 0;
  while (head < a.length && head < b.length && a[head] === b[head]) head++;
  let tail = 0;
  while (tail < a.length - head && tail < b.length - head && a[a.length - 1 - tail] === b[b.length - 1 - tail]) tail++;
  const same = (t) => ({ k: ' ', t });
  return collapse([...a.slice(0, head).map(same), ...middle(a.slice(head, a.length - tail), b.slice(head, b.length - tail)), ...a.slice(a.length - tail).map(same)]);
}

const cut = (rows, max, what) => (rows.length > max ? [...rows.slice(0, max), { k: '…', t: `${rows.length - max} more ${what} lines not shown` }] : rows);

function middle(a, b) {
  const removed = () => cut(a.map((t) => ({ k: '-', t })), MAX_ROWS / 2, 'removed');
  const added = () => cut(b.map((t) => ({ k: '+', t })), MAX_ROWS / 2, 'added');
  if (!a.length || !b.length || a.length * b.length > MAX_CELLS) return [...removed(), ...added()];
  const w = b.length + 1;
  const dp = new Uint16Array((a.length + 1) * w);
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      dp[i * w + j] = a[i] === b[j] ? dp[(i + 1) * w + j + 1] + 1 : Math.max(dp[(i + 1) * w + j], dp[i * w + j + 1]);
    }
  }
  const out = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) { out.push({ k: ' ', t: a[i] }); i++; j++; }
    else if (dp[(i + 1) * w + j] >= dp[i * w + j + 1]) out.push({ k: '-', t: a[i++] });
    else out.push({ k: '+', t: b[j++] });
  }
  while (i < a.length) out.push({ k: '-', t: a[i++] });
  while (j < b.length) out.push({ k: '+', t: b[j++] });
  return out;
}

/** Keeps three lines of context around each change and folds the rest into one "… N unchanged lines" row. */
function collapse(rows, ctx = 3) {
  const keep = rows.map((r) => r.k !== ' ');
  const near = rows.map((_, i) => { for (let d = -ctx; d <= ctx; d++) if (keep[i + d]) return true; return false; });
  const out = [];
  let skipped = 0;
  rows.forEach((r, i) => {
    if (near[i]) {
      if (skipped) out.push({ k: '…', t: `${skipped} unchanged lines` });
      skipped = 0;
      out.push(r);
    } else skipped++;
  });
  if (skipped) out.push({ k: '…', t: `${skipped} unchanged lines` });
  return out;
}
