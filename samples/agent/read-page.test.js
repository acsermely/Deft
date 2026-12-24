import { test, assert } from '/_barebone/v1/test.js';
import { TOOL_OUT, READ_OUT, formatPage, readWhole, readLimit, readStart, fitRows, tailRows, listed, windowText, windowNote, byteWindow, clipChars } from './read-page.js';

const lines = (n, f = (i) => `line ${i}`) => Array.from({ length: n }, (_, i) => f(i + 1));

test('the output limit is 50000 characters, and the read name is the same number', () => {
  assert.equal(TOOL_OUT, 50000);
  assert.equal(READ_OUT, TOOL_OUT);
});

test('a short file shows every line and the line count', () => {
  assert.equal(formatPage({ data: 'a\nb\n', truncated: false, totalLines: 2 }, 1), '    1  a\n    2  b\n(2 lines in the file)');
});

test('a truncated page ends with the exact offset to read next', () => {
  const out = formatPage({ data: lines(3).join('\n') + '\n', truncated: true, totalLines: 5000 }, 10);
  assert.equal(out.split('\n').at(-1), '[lines 10-12 of 5000 shown. Read again with offset 13 to continue.]');
});

test('output over the budget is cut at a line boundary, and the next offset is exact', () => {
  const row = 'x'.repeat(990);
  const data = Array.from({ length: 80 }, () => row).join('\n') + '\n';
  const out = formatPage({ data, truncated: false, totalLines: 80 }, 1);
  const shown = out.split('\n').filter((l) => /^\s*\d+  /.test(l));
  assert.equal(out.length <= TOOL_OUT, true, `length ${out.length}`);
  assert.equal(out.endsWith(`Read again with offset ${shown.length + 1} to continue.]`), true);
});

test('a line over 2000 characters is cut with a note', () => {
  const out = formatPage({ data: 'y'.repeat(2500) + '\n', truncated: false, totalLines: 1 }, 1);
  assert.equal(out.includes('[line cut: 500 more characters]'), true);
});

test('an offset past the end says so', () => {
  assert.equal(formatPage({ data: '', truncated: false, totalLines: 3 }, 9), '(no lines from offset 9: the file has 3 lines)');
});

test('the tail text goes after the count', () => {
  assert.equal(formatPage({ data: 'a', truncated: false, totalLines: 1 }, 1, ', staged version').endsWith('(1 lines in the file, staged version)'), true);
});

test('limits: default and maximum 2000 lines, offsets from 1', () => {
  assert.equal(readLimit(undefined), 2000);
  assert.equal(readLimit(9999), 2000);
  assert.equal(readLimit(0), 2000);
  assert.equal(readLimit(10), 10);
  assert.equal(readStart(-4), 1);
  assert.equal(readStart('7'), 7);
});

test('fitRows keeps the top rows that fit and counts the rest; tailRows keeps the bottom ones', () => {
  const rows = Array.from({ length: 100 }, () => 'r'.repeat(1000));
  const top = fitRows(rows, 10000);
  assert.equal(top.rows.length, 9);
  assert.equal(top.cut, 91);
  const bottom = tailRows(rows, 10000);
  assert.equal(bottom.rows.length, 9);
  assert.equal(bottom.cut, 91);
});

test('fitRows always keeps one row, however long', () => {
  assert.equal(fitRows(['x'.repeat(60000)], 100).rows.length, 1);
});

test('listed says how many lines were left out and what to do', () => {
  const rows = Array.from({ length: 2000 }, () => 'y'.repeat(60));
  const out = listed(rows, { what: 'entries', more: 'List a subfolder.' });
  assert.equal(out.endsWith('more entries not shown. List a subfolder.]'), true);
  assert.equal(out.length <= TOOL_OUT, true);
  assert.equal(listed(['a', 'b']), 'a\nb');
});

test('windowText cuts at a line break and gives the offset to continue', () => {
  const s = Array.from({ length: 30 }, (_, i) => `line ${i}`).join('\n');
  const w = windowText(s, 0, 40);
  assert.equal(w.text.endsWith('\n'), true);
  assert.equal(w.more, true);
  assert.equal(w.next, w.text.length);
  assert.equal(windowNote(w, 'Go on.').startsWith(`[cut: characters 1-${w.next} of ${s.length} shown. Continue at offset ${w.next}. Go on.]`), true);
  assert.equal(windowText('short', 0).more, false);
  assert.equal(windowNote(windowText('short', 0)), '');
});

test('windowText does not split a surrogate pair', () => {
  const s = `${'a'.repeat(9)}😀${'b'.repeat(20)}`;
  const w = windowText(s, 0, 10);
  assert.equal(w.text.length, 9);
  assert.equal(w.next, 9);
});

test('windowText continues from its offset to the end', () => {
  const s = 'x'.repeat(100);
  const first = windowText(s, 0, 60);
  const rest = windowText(s, first.next, 60);
  assert.equal(first.text.length + rest.text.length, 100);
  assert.equal(rest.more, false);
});

test('byteWindow never splits a multi-byte character, from either end', () => {
  const text = `${'é'.repeat(30)}\n${'日'.repeat(40)}`;
  const bytes = new TextEncoder().encode(text);
  const dec = new TextDecoder('utf-8', { fatal: true });
  for (let budget = 5; budget < 60; budget += 7) {
    let at = 0;
    let joined = '';
    for (let guard = 0; guard < 200; guard++) {
      const w = byteWindow(bytes, at, budget);
      joined += dec.decode(w.bytes);
      if (!w.more) break;
      at = w.next;
    }
    assert.equal(joined, text, `budget ${budget}`);
  }
});

test('byteWindow starting inside a character moves to the next character start', () => {
  const bytes = new TextEncoder().encode('é!');
  const w = byteWindow(bytes, 1, 10);
  assert.equal(new TextDecoder().decode(w.bytes), '!');
});

test('clipChars says how many characters were left out', () => {
  assert.equal(clipChars('abcdef', 4), 'abcd [+2 characters]');
  assert.equal(clipChars('abc', 4), 'abc');
});

// A fake bridge: a file of n lines, served in pages of at most `page` lines the way files.read does.
const serve = (text, page = 2000) => {
  const rows = text.split('\n');
  const endsNl = text.endsWith('\n');
  if (endsNl) rows.pop();
  return async (offset, limit) => {
    const n = Math.min(limit, page);
    const slice = rows.slice(offset - 1, offset - 1 + n);
    const more = offset - 1 + slice.length < rows.length;
    const data = slice.join('\n') + (slice.length && (more || endsNl) ? '\n' : '');
    return { data, truncated: more };
  };
};

test('a file longer than one page is read whole, with its final newline', async () => {
  const text = lines(5003).join('\n') + '\n';
  assert.equal(await readWhole(serve(text)), text);
});

test('a file without a final newline stays without one, across pages', async () => {
  const text = lines(4500).join('\n');
  assert.equal(await readWhole(serve(text)), text);
});

test('a file that is exactly one page, with its final newline', async () => {
  const text = lines(2000).join('\n') + '\n';
  assert.equal(await readWhole(serve(text)), text);
});

test('a bridge that returns pages without a trailing newline still joins to the exact text', async () => {
  const text = lines(4001).join('\n');
  const noNl = async (offset, limit) => {
    const rows = text.split('\n');
    const slice = rows.slice(offset - 1, offset - 1 + Math.min(limit, 2000));
    return { data: slice.join('\n'), truncated: offset - 1 + slice.length < rows.length };
  };
  assert.equal(await readWhole(noNl), text);
});

test('an empty file is the empty text', async () => {
  assert.equal(await readWhole(async () => ({ data: '', truncated: false })), '');
});

test('a page that says more follows but gives no text is an error, not a short file', async () => {
  await assert.rejects(() => readWhole(async () => ({ data: '', truncated: true })));
});
