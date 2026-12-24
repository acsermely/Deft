// Letter-pair similarity (Dice), for "did you mean" hints: a wrong path, or a line of the file close to old_text.
const pairs = (s) => {
  const m = new Map();
  for (let i = 0; i < s.length - 1; i++) m.set(s.slice(i, i + 2), (m.get(s.slice(i, i + 2)) || 0) + 1);
  return m;
};

/** 0 (nothing alike) to 1 (the same text). Equal single characters count as alike. */
export function similarity(a, b) {
  const x = String(a).toLowerCase();
  const y = String(b).toLowerCase();
  if (x === y) return 1;
  const pa = pairs(x);
  const pb = pairs(y);
  let shared = 0;
  let na = 0;
  let nb = 0;
  for (const v of pa.values()) na += v;
  for (const v of pb.values()) nb += v;
  for (const [g, c] of pa) shared += Math.min(c, pb.get(g) || 0);
  return na + nb ? (2 * shared) / (na + nb) : 0;
}

/** Up to n of `paths` whose file name is close to the file name of `target`, best first. */
export function similarPaths(target, paths, n = 3) {
  const name = (p) => String(p).split('/').pop();
  const want = name(target);
  return paths
    .map((p) => ({ p, score: similarity(want, name(p)) }))
    .filter((x) => x.score >= 0.4)
    .sort((a, b) => b.score - a.score)
    .slice(0, n)
    .map((x) => x.p);
}
