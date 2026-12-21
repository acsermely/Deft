// Contacts names: the order, the letter groups and the search, for names in any alphabet.
const plain = (s) => String(s || '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();

export function initials(name) {
  const words = String(name || '').trim().split(/\s+/).filter(Boolean).slice(0, 2);
  return words.map((w) => [...w][0]).join('').toUpperCase() || '?';
}
/** The heading a name is under: its first letter without the accent (Á is under A), or # for a number or a sign. */
export function letter(name) {
  const first = [...plain(name).trim()][0] || '';
  return /\p{L}/u.test(first) ? first.toUpperCase() : '#';
}
/** Contacts sorted by name and grouped by letter; # comes last. */
export function sections(rows) {
  const groups = new Map();
  for (const c of rows.slice().sort((a, b) => (a.name || '').localeCompare(b.name || ''))) {
    const key = letter(c.name);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(c);
  }
  return [...groups].map(([key, list]) => ({ letter: key, rows: list }))
    .sort((a, b) => (a.letter === '#') - (b.letter === '#') || a.letter.localeCompare(b.letter));
}
const digits = (s) => String(s).replace(/\D/g, '');
/** Every word typed is somewhere in the contact, accents ignored; a number matches however it is spaced. */
export function matches(c, query) {
  const words = plain(query).split(/\s+/).filter(Boolean);
  const text = plain([c.name, c.org, ...(c.emails || []), ...(c.phones || [])].join(' '));
  if (words.every((w) => text.includes(w))) return true;
  return /^[\d\s()+/.-]+$/.test(query) && digits(query).length > 1 && (c.phones || []).some((p) => digits(p).includes(digits(query)));
}
