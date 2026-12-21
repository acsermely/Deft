// A small line diff for the approval cards: what a write or edit changes, as rows of { k: '+' | '-' | ' ', t }.
// Longest common subsequence on the lines; very large inputs fall back to "all removed, all added".
const MAX = 600;

export function diffLines(before, after) {
  const a = before === '' ? [] : before.split('\n');
  const b = after === '' ? [] : after.split('\n');
  if (a.length > MAX || b.length > MAX) return [...a.slice(0, 30).map((t) => ({ k: '-', t })), ...b.slice(0, 30).map((t) => ({ k: '+', t }))];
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
  return collapse(out);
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
