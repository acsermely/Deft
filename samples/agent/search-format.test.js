import { test, assert } from '/_barebone/v1/test.js';
import { formatMatches, cutAround, searchMax, globMax, pathsText, resultsNote, SEARCH_MAX, GLOB_MAX } from './search-format.js';
import { TOOL_OUT } from './read-page.js';

test('no matches says so', () => {
  assert.equal(formatMatches({ matches: [] }, { pattern: 'x' }), 'No matches.');
});

test('matches print as path:line, context lines with a dash', () => {
  const out = formatMatches({
    matches: [{ path: 'js/a.js', line: 5, text: 'const hit = 1;', before: ['// above'], after: ['// below'] }],
    truncated: false,
  }, { pattern: 'hit' });
  assert.equal(out, 'js/a.js-4-  // above\njs/a.js:5: const hit = 1;\njs/a.js-6-  // below');
});

test('two context lines before a match are numbered in order', () => {
  const out = formatMatches({ matches: [{ path: 'a', line: 10, text: 'm', before: ['p1', 'p2'] }], truncated: false }, { pattern: 'm' });
  assert.equal(out.split('\n')[0], 'a-8-  p1');
  assert.equal(out.split('\n')[1], 'a-9-  p2');
});

test('a line over 2000 characters is cut around the match, with ellipses', () => {
  const text = `${'a'.repeat(1500)}NEEDLE${'b'.repeat(1500)}`;
  const cut = cutAround(text, 'NEEDLE');
  assert.equal(cut.includes('NEEDLE'), true);
  assert.equal(cut.length <= 2002, true);
  assert.equal(cut.startsWith('…') && cut.endsWith('…'), true);
});

test('a line of 2000 characters or fewer is not cut, and ignore case and regex find the match', () => {
  assert.equal(cutAround('short Hit', 'hit', { ignoreCase: true }), 'short Hit');
  const long = `${'x'.repeat(2500)} Token42 ${'y'.repeat(100)}`;
  assert.equal(cutAround(long, 'token\\d+', { regex: true, ignoreCase: true }).includes('Token42'), true);
});

test('a truncated result names what was returned and how to narrow it', () => {
  const out = formatMatches({ matches: [{ path: 'a', line: 1, text: 'x' }], truncated: true }, { pattern: 'x', max: 1 });
  assert.equal(out.endsWith('[matches stopped at 1: more exist. Narrow the pattern, path or glob, or set max_results up to 2000.]'), true);
});

test('when the launcher returns less than asked, the note says narrow, not raise', () => {
  assert.equal(resultsNote(1000, 2000, SEARCH_MAX, 'matches'), '[matches stopped at 1000: more exist. Narrow the pattern, path or glob.]');
});

test('output over the limit stops between matches and says how many were shown', () => {
  const matches = Array.from({ length: 300 }, (_, i) => ({ path: 'p', line: i + 1, text: 'z'.repeat(400) }));
  const out = formatMatches({ matches, truncated: false }, { pattern: 'z', max: 300 });
  assert.equal(/output cut after \d+ of 300 matches/.test(out), true);
  assert.equal(out.length <= TOOL_OUT, true, `length ${out.length}`);
});

test('max_results defaults to 100 and is capped at 2000 (the Android bridge cap)', () => {
  assert.equal(searchMax(undefined), 100);
  assert.equal(searchMax(5000), 2000);
  assert.equal(searchMax(7), 7);
});

test('glob defaults to 100 and is capped at 5000', () => {
  assert.equal(globMax(undefined), 100);
  assert.equal(globMax(9000), GLOB_MAX);
  assert.equal(GLOB_MAX, 5000);
});

test('pathsText lists the paths, and says when the launcher stopped short', () => {
  assert.equal(pathsText({ paths: [] }, 100), 'No files match.');
  assert.equal(pathsText({ paths: ['a', 'b'], truncated: false }, 100), 'a\nb');
  assert.equal(pathsText({ paths: ['a', 'b'], truncated: true }, 2), 'a\nb\n[files stopped at 2: more exist. Narrow the pattern, path or glob, or set max_results up to 5000.]');
});

test('pathsText cuts a long list at the output limit with a note', () => {
  const paths = Array.from({ length: 2000 }, (_, i) => `folder/file-${i}-${'n'.repeat(60)}.txt`);
  const out = pathsText({ paths, truncated: false }, 5000);
  assert.equal(out.includes('more paths not shown'), true);
  assert.equal(out.length <= TOOL_OUT, true);
});
