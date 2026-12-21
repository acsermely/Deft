// Files names tests: sizes, order, and names that would overwrite a file.
import { test, assert } from '/_barebone/v1/test.js';
import { sizeText, sorted, problem, copyName, join } from './names.js';

const rows = [{ name: 'Report.pdf' }, { name: 'Report (copy).pdf' }];

test('sizes are readable', () => assert.equal([0, 812, 1500, 4823411, 734003200, 999999].map(sizeText), ['0 B', '812 B', '1.5 KB', '4.8 MB', '734 MB', '1.0 MB']));
test('folders come first and numbers count', () => assert.equal(sorted([{ name: 'a10' }, { name: 'z', isDir: true }, { name: 'a2' }]).map((r) => r.name), ['z', 'a2', 'a10']));
test('a name that exists is refused, in any case', () => {
  assert(problem('report.PDF', rows));
  assert(problem('a/b', rows));
  assert.equal(problem('REPORT.pdf', rows, 'Report.pdf'), '');
});
test('a copy gets a free name', () => {
  assert.equal(copyName('Report.pdf', rows), 'Report (copy 2).pdf');
  assert.equal(copyName('.env', []), '.env (copy)');
});
test('paths join', () => assert.equal([join('', 'a'), join('/x/', 'a')], ['a', '/x/a']));
