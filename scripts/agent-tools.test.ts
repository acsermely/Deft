// The Agent's read, search, edit and todo tools (samples/agent/fs-tools.js, develop-tools.js) run against a fake bridge:
// paged reads, the "no such file" hint, batch edits that save once or not at all, grep context, and app_read / app_edit
// errors. The pure logic has its own tests in samples/agent/*.test.js (run by scripts/app-tests.ts). Run with
// `bun test ./scripts/agent-tools.test.ts`.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { mock, test, expect } from 'bun:test';

const AGENT = resolve(import.meta.dir, '../samples/agent');
// The cache-busting suffix the Agent's modules import each other with; read, not copied, so a bump changes nothing here.
const V = readFileSync(resolve(AGENT, 'harness.js'), 'utf8').match(/from '\.\/api\.js\?v=(\d+)'/)?.[1];
if (!V) throw new Error('harness.js: no ?v= suffix found');
const mod = (name: string) => `${AGENT}/${name}.js?v=${V}`;

// A fake launcher: the user's files as lines of text, and one app's staged files.
const home: Record<string, string> = {};
const staged: Record<string, string> = {};
const calls: Array<[string, any]> = [];
const fetched: string[] = [];
const pages: Record<string, string> = {};
const notFound = (p: string) => Object.assign(new Error(`no such file: ${p}`), { code: 'not_found' });

// Pages the way files.read / develop.read do: `limit` lines from `offset`, `truncated` when more follow.
const page = (text: string, offset = 1, limit = 2000) => {
  const rows = text.split('\n');
  const endsNl = text.endsWith('\n');
  if (endsNl) rows.pop();
  const slice = rows.slice(offset - 1, offset - 1 + limit);
  const more = offset - 1 + slice.length < rows.length;
  return { data: slice.join('\n') + (slice.length && (more || endsNl) ? '\n' : ''), truncated: more, totalLines: rows.length };
};

async function bridge(method: string, args: any) {
  calls.push([method, args]);
  switch (method) {
    case 'files.read': if (!(args.path in home)) throw notFound(args.path); return { ...page(home[args.path], args.offset, args.limit), mime: 'text/plain' };
    case 'files.stat': return { path: args.path, exists: args.path in home, isDir: false, size: (home[args.path] || '').length };
    case 'files.listDir': {
      if (args.path === '/big') return Array.from({ length: 2000 }, (_, i) => ({ name: `entry-${i}-${'n'.repeat(60)}.txt`, path: `/big/entry-${i}-${'n'.repeat(60)}.txt`, isDir: false, size: 1 }));
      return ['/notes/notes.txt', '/notes/other.md'].map((p) => ({ name: p.split('/').pop(), path: p, isDir: false, size: 1 }));
    }
    case 'files.glob': return { paths: Array.from({ length: 3 }, (_, i) => `/notes/g${i}.md`), truncated: false };
    case 'files.write': home[args.path] = args.content; return null;
    case 'files.edit': {
      const n = home[args.path].split(args.oldText).length - 1;
      home[args.path] = home[args.path].split(args.oldText).join(args.newText);
      return { replacements: n };
    }
    case 'files.grep': return { matches: [{ path: '/notes/a.js', line: 2, text: 'const hit = 1;', before: ['// above'], after: ['// below'] }], truncated: false };
    case 'develop.read': if (!(args.path in staged)) throw notFound(args.path); return { ...page(staged[args.path], args.offset, args.limit), totalLines: undefined, staged: true };
    case 'develop.files': return { files: Object.keys(staged).map((path) => ({ path, size: staged[path].length, state: 'modified' })) };
    case 'develop.write': staged[args.path] = args.content; return { path: args.path, bytes: args.content.length, created: false };
    case 'develop.edit': {
      const n = staged[args.path].split(args.oldText).length - 1;
      staged[args.path] = staged[args.path].split(args.oldText).join(args.newText);
      return { replacements: n };
    }
    case 'net.fetch': fetched.push(args.url); return { status: 200, url: args.url, headers: { 'content-type': 'text/plain' }, body: pages[args.url] ?? '' };
    default: throw new Error(`fake bridge: no ${method}`);
  }
}

mock.module('/_barebone/v1/bridge.js', () => ({ call: bridge, supports: () => false }));
mock.module('/_barebone/v1/app.js', () => ({ toast: () => undefined }));

// Browser-only modules that develop-tools.js loads: the sandbox reads location at load time.
// What the checker and the linter answer is set by each test: app_verify and app_write read them.
let checkAnswer: () => Promise<any> = async () => ({});
let lintAnswer: () => Promise<any> = async () => ({ findings: [], errors: 0, warnings: 0 });
mock.module(mod('sandbox'), () => ({ runChecks: () => checkAnswer(), previewFindings: () => [] }));
mock.module(mod('lint'), () => ({ lintDraft: () => lintAnswer(), catalog: {} }));
mock.module(mod('draft'), () => ({ forget: () => undefined, readDraft: async () => ({}) }));
mock.module(mod('docs'), () => ({ docsRead: async () => '' }));

const fs = await import(mod('fs-tools'));
const dt = await import(mod('develop-tools'));
const checks = await import(mod('checks'));
const EXEC = fs.EXEC;
const DEV = dt.DEV_EXEC;
const lines = (n: number, f = (i: number) => `line ${i}`) => Array.from({ length: n }, (_, i) => f(i + 1)).join('\n') + '\n';
const reset = () => { for (const k of Object.keys(home)) delete home[k]; for (const k of Object.keys(staged)) delete staged[k]; calls.length = 0; };

test('read: a file of 2500 lines shows 2000, then the rest from the offset it names', async () => {
  reset();
  home['/notes/big.txt'] = lines(2500);
  const first = await EXEC.read({ path: '/notes/big.txt' });
  expect(first).toContain('[lines 1-2000 of 2500 shown. Read again with offset 2001 to continue.]');
  const second = await EXEC.read({ path: '/notes/big.txt', offset: 2001 });
  expect(second).toContain('2500  line 2500');
  expect(second.endsWith('(2500 lines in the file, type text/plain)')).toBe(true);
});

test('read: a missing file names similar paths from its folder', async () => {
  reset();
  let message = '';
  try { await EXEC.read({ path: '/notes/notes.txtt' }); } catch (e) { message = (e as Error).message; }
  expect(message).toContain('No such file: /notes/notes.txtt. Similar: /notes/notes.txt.');
});

test('edit: one exact match uses the bridge edit, one call', async () => {
  reset();
  home['/notes/a.txt'] = 'one\ntwo\n';
  expect(await EXEC.edit({ path: '/notes/a.txt', old_text: 'two', new_text: 'TWO' })).toBe('Replaced 1 occurrence(s) in /notes/a.txt.');
  expect(home['/notes/a.txt']).toBe('one\nTWO\n');
  expect(calls.filter(([m]) => m === 'files.edit').length).toBe(1);
  expect(calls.some(([m]) => m === 'files.write')).toBe(false);
});

test('edit: a batch saves once; a batch with a failing edit saves nothing', async () => {
  reset();
  home['/notes/a.txt'] = 'alpha\nbeta\n';
  await EXEC.edit({ path: '/notes/a.txt', edits: [{ old_text: 'alpha', new_text: 'A' }, { old_text: 'beta', new_text: 'B' }] });
  expect(home['/notes/a.txt']).toBe('A\nB\n');
  expect(calls.filter(([m]) => m === 'files.write').length).toBe(1);
  reset();
  home['/notes/a.txt'] = 'alpha\nbeta\n';
  let message = '';
  try { await EXEC.edit({ path: '/notes/a.txt', edits: [{ old_text: 'alpha', new_text: 'A' }, { old_text: 'nope', new_text: 'x' }] }); } catch (e) { message = (e as Error).message; }
  expect(home['/notes/a.txt']).toBe('alpha\nbeta\n');
  expect(calls.some(([m]) => m === 'files.write' || m === 'files.edit')).toBe(false);
  expect(message.startsWith('/notes/a.txt: edit 2 of 2 failed, so nothing was saved: old_text was not found.')).toBe(true);
});

test('edit: a whole file longer than one page is edited and saved with its final newline', async () => {
  reset();
  home['/notes/long.txt'] = lines(2600, (i) => (i === 2550 ? 'target' : `row ${i}`));
  await EXEC.edit({ path: '/notes/long.txt', edits: [{ old_text: 'target', new_text: 'done' }, { old_text: 'row 1000\n', new_text: 'ROW 1000\n' }] });
  expect(home['/notes/long.txt'].split('\n')[2549]).toBe('done');
  expect(home['/notes/long.txt'].endsWith('row 2600\n')).toBe(true);
  expect(home['/notes/long.txt'].includes('ROW 1000\n')).toBe(true);
  expect(home['/notes/long.txt'].split('\n').length).toBe(2601);
});

test('grep: context lines are printed around each match', async () => {
  reset();
  const out = await EXEC.grep({ path: '/notes', pattern: 'hit', context: 1 });
  expect(out).toBe('/notes/a.js-1-  // above\n/notes/a.js:2: const hit = 1;\n/notes/a.js-3-  // below');
  const arg = calls.find(([m]) => m === 'files.grep')![1];
  expect(arg.maxResults).toBe(100);
});

test('app_read: pages the staged file and names the staged version', async () => {
  reset();
  staged['js/app.js'] = lines(2100);
  const out = await DEV.app_read({ path: 'js/app.js' }, 'demo');
  expect(out).toContain('Read again with offset 2001 to continue.');
  expect(out.endsWith('(2100 lines in the file)') || out.includes('[lines 1-2000 of')).toBe(true);
});

test('app_read: a missing file names similar staged paths', async () => {
  reset();
  staged['js/app.js'] = 'x\n';
  staged['js/apps.js'] = 'y\n';
  let message = '';
  try { await DEV.app_read({ path: 'js/app.jss' }, 'demo'); } catch (e) { message = (e as Error).message; }
  expect(message).toContain('No such file in this app: js/app.jss. Similar: js/app.js, js/apps.js.');
});

test('app_edit: a text that is not there changes nothing and says where to look', async () => {
  reset();
  staged['js/app.js'] = 'function go() {\n  return 1;\n}\n';
  let message = '';
  try { await DEV.app_edit({ path: 'js/app.js', old_text: 'function run() {\n  return 1;\n}', new_text: 'x' }, 'demo'); } catch (e) { message = (e as Error).message; }
  expect(message).toContain('old_text was not found.');
  expect(message).toContain('1| function go() {');
  expect(calls.some(([m]) => m === 'develop.write' || m === 'develop.edit')).toBe(false);
});

test('todo: a valid list gives the summary and the list; an invalid one names the todo', async () => {
  const out = await DEV.todo({ todos: [{ content: 'Plan', status: 'completed' }, { content: 'Build', status: 'in_progress' }] }, 'demo');
  expect(out).toBe('Todo: 1 done, 1 in progress, 0 pending.\n[x] Plan\n[~] Build');
  let message = '';
  try { await DEV.todo({ todos: [{ content: 'a', status: 'doing' }] }, 'demo'); } catch (e) { message = (e as Error).message; }
  expect(message).toBe('todo 1: status must be pending, in_progress or completed.');
});

test('edit: a file over 5 MB is refused, because the bridge would only read its first part', async () => {
  reset();
  home['/notes/big.txt'] = `${'x'.repeat(99)}\n`.repeat(60000);
  let message = '';
  try { await fs.EXEC.edit({ path: '/notes/big.txt', old_text: 'xxx ', new_text: 'y' }); } catch (e) { message = (e as Error).message; }
  expect(message).toContain('too big to edit');
  expect(calls.some(([m]) => m === 'files.write' || m === 'files.edit')).toBe(false);
});

test('preview: an edit shows the diff of the new text, and an edit that does not apply throws before any card', async () => {
  reset();
  home['/notes/a.txt'] = 'one\ntwo\nthree\n';
  const p = await fs.preview('edit', { path: '/notes/a.txt', old_text: 'two', new_text: 'TWO' }, true);
  expect(p.rows.filter((r: any) => r.k === '+').map((r: any) => r.t)).toEqual(['TWO']);
  let message = '';
  try { await fs.preview('edit', { path: '/notes/a.txt', old_text: 'four', new_text: 'x' }, true); } catch (e) { message = (e as Error).message; }
  expect(message).toContain('old_text was not found.');
});

test('ls: every entry that fits is listed, and the note says how many were left out', async () => {
  reset();
  const out = await EXEC.ls({ path: '/big' });
  expect(out.length <= 50000).toBe(true);
  expect(out.startsWith('file /big/entry-0-')).toBe(true);
  expect(/\[\d+ more entries not shown\. List a subfolder to see them\.\]$/.test(out)).toBe(true);
  expect(out.includes('entry-1999-')).toBe(false);
});

test('ls: a small folder lists every entry with no note', async () => {
  reset();
  const out = await EXEC.ls({ path: '/notes' });
  expect(out).toBe('file /notes/notes.txt  1 B\nfile /notes/other.md  1 B');
});

test('grep: 100 results by default, and max_results is passed on up to 2000', async () => {
  reset();
  await EXEC.grep({ path: '/notes', pattern: 'hit' });
  expect(calls.find(([m]) => m === 'files.grep')![1].maxResults).toBe(100);
  reset();
  await EXEC.grep({ path: '/notes', pattern: 'hit', max_results: 5000 });
  expect(calls.find(([m]) => m === 'files.grep')![1].maxResults).toBe(2000);
});

test('glob: 100 by default, and max_results is passed on up to 5000', async () => {
  reset();
  expect(await EXEC.glob({ path: '/notes', pattern: '*.md' })).toBe('/notes/g0.md\n/notes/g1.md\n/notes/g2.md');
  expect(calls.find(([m]) => m === 'files.glob')![1].maxResults).toBe(100);
  reset();
  await EXEC.glob({ path: '/notes', pattern: '*.md', max_results: 9000 });
  expect(calls.find(([m]) => m === 'files.glob')![1].maxResults).toBe(5000);
});

test('web_fetch: a long page is cut at a line inside the wrapper, and the offset continues it from the same copy', async () => {
  reset();
  const url = 'https://example.com/long';
  pages[url] = Array.from({ length: 3000 }, (_, i) => `row ${i} ${'w'.repeat(30)}`).join('\n');
  const first = await EXEC.web_fetch({ url });
  expect(first.startsWith(`<web_page url="${url}" status="200">\n`)).toBe(true);
  expect(first.endsWith('\n</web_page>')).toBe(true);
  const note = first.match(/\[cut: characters 1-(\d+) of (\d+) shown\. Continue at offset (\d+)\./);
  expect(note !== null).toBe(true);
  const next = Number(note![3]);
  expect(first.length <= 50000 + 300).toBe(true);
  const second = await EXEC.web_fetch({ url, offset: next });
  expect(second.includes('row 0 ')).toBe(false);
  expect(second.startsWith(`<web_page url="${url}" status="200">\nrow `)).toBe(true);
  expect(fetched.filter((u) => u === url).length).toBe(1);
});

test('web_fetch: a page that fits has no note, and a non-https address is refused', async () => {
  reset();
  const url = 'https://example.com/short';
  pages[url] = 'hello';
  expect(await EXEC.web_fetch({ url })).toBe(`<web_page url="${url}" status="200">\nhello\n</web_page>`);
  let message = '';
  try { await EXEC.web_fetch({ url: 'http://example.com/' }); } catch (e) { message = (e as Error).message; }
  expect(message).toBe('Only https URLs can be fetched.');
});

// --- Checks: a checker failure is never a failed test, and the model is told so in plain words. ---

const lintFinding = (path: string, id: string, severity: 'error' | 'warn') => ({ path, line: 1, col: 1, id, severity, message: 'a message' });
const passRun = (extra: any = {}) => ({ r: { findings: [], ok: true, rendered: { title: 'Demo', text: 'Hi', elements: 3 }, tests: { passed: 1, failed: 0, results: [{ name: 'a.test.js › works', ok: true }] }, ...extra } });

test('checks: a test page that never loads is not run, with a reason, not a failed test', () => {
  const t = checks.testsEnded(new Error('The draft frame failed: boom'));
  expect(t.notRun).toBe('The draft frame failed: boom');
  expect(t.failed).toBe(0);
  expect(checks.testsFinished(null).notRun).toBe('the test runner did not load');
});

test('checks: a run that starts and does not finish is a failure that says which phase', () => {
  const t = checks.testsEnded(new Error('timeout: tested'));
  expect(t.failed).toBe(1);
  expect(t.results[0].message).toBe('the tests did not finish within 40 seconds (an endless loop in a test or in the code it calls?)');
});

test('checks: the test page is loaded once more after a failure, and no more than that', async () => {
  let n = 0;
  expect(await checks.tryLoads(async () => { if (++n === 1) throw new Error('timeout: ready'); })).toBe(null);
  expect(n).toBe(2);
  n = 0;
  const failure = await checks.tryLoads(async () => { n++; throw new Error('timeout: loaded'); });
  expect(n).toBe(checks.TEST_PAGE_TRIES);
  expect(failure.message).toBe('timeout: loaded');
});

test('checks: checker timeouts are said in plain words', () => {
  expect(checks.plainFailure('timeout: ready')).toBe("the Agent's checker frame did not start within 15 seconds");
  expect(checks.plainFailure('timeout: loaded')).toBe('the page did not finish loading within 20 seconds');
  expect(checks.plainFailure('The draft frame failed: boom')).toBe('The draft frame failed: boom');
});

test('checks: FL502 is left out of what the Agent sees; the other rules stay', () => {
  expect(checks.forAgent([{ id: 'FL502' }, { id: 'FL303' }]).map((f: any) => f.id)).toEqual(['FL303']);
});

test('checks: test results from the page count passed and failed, a file that did not load included', () => {
  const t = checks.testsFinished({
    files: [{ file: 'a.test.js', error: 'SyntaxError' }],
    results: [{ file: 'b.test.js', name: 'ok', ok: true }, { file: 'b.test.js', name: 'bad', ok: false, error: 'nope' }],
  });
  expect(t.passed).toBe(1);
  expect(t.failed).toBe(2);
  expect(t.results.map((r: any) => r.name)).toEqual(['a.test.js did not load', 'b.test.js › ok', 'b.test.js › bad']);
});

test('verdict: a test page that did not load gives NOT VERIFIED with the exact prefix, never FAIL, and shows the page', () => {
  const run = passRun({ tests: checks.notRun("the Agent's checker frame did not start within 15 seconds") });
  const v = dt.verdictFor({ findings: [], errors: 0, warnings: 0 }, run);
  expect(v.startsWith('NOT VERIFIED: the app page loaded, but its tests could not run')).toBe(true);
  expect(v).toContain('rendered: title "Demo", 3 elements');
  expect(v).toContain("tests: not run (the Agent's checker frame did not start within 15 seconds)");
  expect(v).toContain('do not change the app for it');
  expect(v).toContain('tell the user the tests did not run');
  expect(v.includes('FAIL')).toBe(false);
});

test('verdict: a test runner that did not load is the same NOT VERIFIED', () => {
  const v = dt.verdictFor(null, passRun({ tests: checks.notRun('the test runner did not load') }));
  expect(v.startsWith('NOT VERIFIED: ')).toBe(true);
  expect(v).toContain('(the test runner did not load)');
});

test('verdict: lint errors still make FAIL when the tests did not run', () => {
  const v = dt.verdictFor({ findings: [lintFinding('js/app.js', 'FL100', 'error')], errors: 1, warnings: 0 }, passRun({ tests: checks.notRun('x') }));
  expect(v.startsWith('FAIL: 1 lint error(s)')).toBe(true);
  expect(v).toContain('tests: not run (x)');
});

test('verdict: console errors make NOT CLEAN when the tests did not run', () => {
  const v = dt.verdictFor(null, passRun({ findings: [{ level: 'error', source: 'console', message: 'boom' }], ok: false, tests: checks.notRun('x') }));
  expect(v.startsWith('NOT CLEAN: findings below.')).toBe(true);
  expect(v).toContain('tests: not run (x)');
  expect(v.includes('NOT VERIFIED')).toBe(false);
});

test('verdict: a test that fails is still FAIL, with its name and message', () => {
  const v = dt.verdictFor(null, { r: { findings: [], ok: false, tests: { passed: 0, failed: 1, results: [{ name: 'a.test.js › works', ok: false, message: 'nope' }] } } });
  expect(v.startsWith('FAIL: 1 test(s) failed')).toBe(true);
  expect(v).toContain('FAIL a.test.js › works: nope');
});

test('verdict: a test run that times out is FAIL and names the phase', () => {
  const v = dt.verdictFor(null, { r: { findings: [], ok: false, tests: checks.testsEnded(new Error('timeout: tested')) } });
  expect(v.startsWith('FAIL: 1 test(s) failed')).toBe(true);
  expect(v).toContain('the tests did not finish within 40 seconds (an endless loop in a test or in the code it calls?)');
});

test('verdict: a checker that did not start is NOT VERIFIED in plain words', () => {
  const v = dt.verdictFor(null, { e: new Error('timeout: ready') });
  expect(v.startsWith("NOT VERIFIED: the app could not be run here (the Agent's checker frame did not start within 15 seconds)")).toBe(true);
  expect(v.includes('timeout:')).toBe(false);
  const frame = dt.verdictFor(null, { e: new Error('The draft frame failed: boom') });
  expect(frame.startsWith('NOT VERIFIED: the app could not be run here (The draft frame failed: boom)')).toBe(true);
});

test('verdict: warnings are listed in full on PASS too, and do not turn PASS into a failure', () => {
  const lint = { findings: [lintFinding('js/app.js', 'FL300', 'warn'), lintFinding('js/b.js', 'FL301', 'warn')], errors: 0, warnings: 2 };
  const v = dt.verdictFor(lint, passRun());
  expect(v.startsWith(dt.VERIFY_PASS)).toBe(true);
  expect(v).toContain('js/app.js:1:1 warn FL300 a message');
  expect(v).toContain('js/b.js:1:1 warn FL301 a message');
});

test('app_verify: a PASS with lint warnings lists the warnings', async () => {
  reset();
  lintAnswer = async () => ({ findings: [lintFinding('js/app.js', 'FL300', 'warn')], errors: 0, warnings: 1 });
  checkAnswer = async () => passRun().r;
  const out = await DEV.app_verify({}, 'demo');
  expect(out.startsWith(dt.VERIFY_PASS)).toBe(true);
  expect(out).toContain('js/app.js:1:1 warn FL300 a message');
  lintAnswer = async () => ({ findings: [], errors: 0, warnings: 0 });
  checkAnswer = async () => ({});
});

test('app_write: after a write only the errors of that file are listed; warnings are counted for app_verify', async () => {
  reset();
  staged['js/app.js'] = 'x\n';
  lintAnswer = async () => ({ findings: [lintFinding('js/app.js', 'FL300', 'warn'), lintFinding('js/app.js', 'FL301', 'warn'), lintFinding('js/app.js', 'FL302', 'warn'), lintFinding('js/other.js', 'FL303', 'warn')], errors: 0, warnings: 4 });
  const quiet = await DEV.app_write({ path: 'js/app.js', content: 'y\n' }, 'demo');
  expect(quiet.endsWith('Lint: no errors (3 warnings; app_verify lists them at the end)')).toBe(true);
  expect(quiet.includes('FL300')).toBe(false);
  lintAnswer = async () => ({ findings: [lintFinding('js/app.js', 'FL100', 'error'), lintFinding('js/app.js', 'FL301', 'warn')], errors: 1, warnings: 1 });
  const loud = await DEV.app_write({ path: 'js/app.js', content: 'z\n' }, 'demo');
  expect(loud).toContain('Lint: 1 error(s) in this file. Fix them before you go on.');
  expect(loud).toContain('js/app.js:1:1 error FL100 a message');
  expect(loud.includes('FL301')).toBe(false);
  lintAnswer = async () => ({ findings: [], errors: 0, warnings: 0 });
});

test('app_write: a single warning is counted in the singular', async () => {
  reset();
  lintAnswer = async () => ({ findings: [lintFinding('js/app.js', 'FL300', 'warn')], errors: 0, warnings: 1 });
  const out = await DEV.app_write({ path: 'js/app.js', content: 'q\n' }, 'demo');
  expect(out.endsWith('Lint: no errors (1 warning; app_verify lists them at the end)')).toBe(true);
  lintAnswer = async () => ({ findings: [], errors: 0, warnings: 0 });
});

test('prompt: one sentence in the same reply as the tool calls at a new stage; no line counts; the new verdict named', async () => {
  const { appPrompt } = await import(mod('app-prompt'));
  const p: string = appPrompt('demo');
  expect(p).toContain('in the same reply as its tool calls');
  expect(p).toContain('Do not draft whole files in your thinking first');
  expect(p).toContain('NOT VERIFIED');
  expect(/\d+ lines/.test(p)).toBe(false);
});
