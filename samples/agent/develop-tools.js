// The tools for an app workspace: the model reads and changes the STAGED copy of one app (the slug is the workspace's,
// never an argument). A finished turn goes live by itself and can be undone, so writes need no approval card. There is deliberately
// no apply, preview or discard tool: those are buttons only the user can press. The definitions are in tool-schemas.js.
import { dev, refreshSoon, beforeWrite } from './develop.js?v=37';
import { forget } from './draft.js?v=37';
import { lintDraft } from './lint.js?v=37';
import { runChecks, previewFindings } from './sandbox.js?v=37';
import { EXEC } from './fs-tools.js?v=37';
import { docsRead } from './docs.js?v=37';
import { DEV_TOOLS } from './tool-schemas.js?v=37';
import { readStart, readLimit, formatPage, readWhole, listed, tailRows, clipChars, windowText, TOOL_OUT } from './read-page.js?v=37';
import { searchMax, formatMatches, globMax, pathsText } from './search-format.js?v=37';
import { similarPaths } from './similar.js?v=37';
import { runEdit, editSummary } from './file-edit.js?v=37';
import { checkTodos, todoReport } from './todo.js?v=37';
import { plainFailure } from './checks.js?v=37';

export { DEV_TOOLS };

const lineOf = (f) => `${f.path}:${f.line}:${f.col} ${f.severity} ${f.id} ${f.message}`;

// After a write only the errors of that file are listed: a warning can be premature (a button the JS has not reached
// yet, a module the main.js has not imported yet), so it is counted and app_verify lists it at the end.
/** Lint lines for one file, as the lines to append to a write or edit result. */
async function lintNote(slug, path) {
  try {
    const r = await lintDraft(slug);
    const mine = (r.findings || []).filter((f) => f.path === path);
    const errors = mine.filter((f) => f.severity === 'error');
    const warnings = mine.length - errors.length;
    if (errors.length) return `\nLint: ${errors.length} error(s) in this file. Fix them before you go on.\n${listed(errors.map(lineOf), { what: 'lint lines', more: 'app_lint lists them all' })}`;
    if (warnings) return `\nLint: no errors (${warnings} warning${warnings === 1 ? '' : 's'}; app_verify lists them at the end)`;
    return '\nLint: clean for this file.';
  } catch (e) { return '\nLint did not run; call app_lint.'; }
}

const findingLine = (f) => `${String(f.level || 'error').toUpperCase()} ${f.source || ''}: ${clipChars(String(f.message || ''), 300)}${f.url ? ` (${f.url}${f.line ? `:${f.line}` : ''})` : ''}`;

// A result longer than the output limit is cut at a line, and the note says so (the model can only read what is shown).
const fit = (s, more = 'Fix the first ones and run the tool again to see the rest.') => {
  const w = windowText(s, 0, TOOL_OUT);
  return w.more ? `${w.text}\n[${w.total - w.next} more characters not shown. ${more}]` : s;
};

export const VERIFY_PASS = 'PASS in the sandbox: the page loads and its tests pass. This does not show how the app behaves with real hardware or other devices; the user finds that out in the app itself.';

export const NOT_RUN_NOTE = 'This is not caused by the app, so do not change the app for it. Run app_verify once more; if it says the same, tell the user the tests did not run.';

/**
 * The verdict app_verify gives. The first word is what harness.js reads: FAIL, NOT CLEAN, NOT VERIFIED or PASS. `lint` is
 * lintDraft's result (or null when lint did not run); `run` is the sandbox's result { r } or its failure { e }. A checker
 * failure is never FAIL: only lint errors, failing tests (the app's code ran and failed) and console errors make FAIL or NOT CLEAN.
 */
export function verdictFor(lint, run) {
  const all = lint?.findings || [];
  const errors = all.filter((f) => f.severity === 'error');
  const warnings = all.filter((f) => f.severity !== 'error');
  const errorLines = errors.length ? `\n${listed(errors.map(lineOf), { what: 'lint errors', more: 'app_lint lists them all' })}` : '';
  // Warnings go last: when a result is cut, they are the part that goes. A PASS lists them too.
  const warningLines = warnings.length ? `\n${listed(warnings.map(lineOf), { what: 'lint warnings', more: 'app_lint lists them all' })}` : '';
  if (run.e) {
    const head = errors.length ? `FAIL: ${errors.length} lint error(s)` : `NOT VERIFIED: the app could not be run here (${plainFailure(run.e.message)})`;
    return `${head}${errorLines}\nOnly lint ran. Check by reading the code: every button has a handler, every import path exists, every bridge method is in docs_read js-bridge. Say to the user that you could not run it.${warningLines}`;
  }
  const r = run.r;
  const findings = r.findings || [];
  const bad = findings.filter((f) => f.level === 'error');
  const tests = r.tests;
  const body = [];
  if (findings.length) body.push(`findings:\n${listed(findings.map(findingLine), { what: 'findings', more: 'Fix the first ones and run app_verify again.' })}`);
  if (r.rendered) body.push(`rendered: title "${clipChars(String(r.rendered.title || ''), 200)}", ${r.rendered.elements ?? '?'} elements\n${clipChars(String(r.rendered.text || '').replace(/\s+/g, ' ').trim(), 4000) || '(no visible text)'}`);
  if (tests?.notRun) body.push(`tests: not run (${clipChars(String(tests.notRun), 300)})`);
  else if (tests) body.push(`tests: ${tests.passed} passed, ${tests.failed} failed\n${listed((tests.results || []).map((t) => `${t.ok ? 'PASS' : 'FAIL'} ${t.name}${t.message ? `: ${clipChars(String(t.message), 300)}` : ''}`), { what: 'tests', more: 'Run app_verify again after a fix to see them.' })}`);
  const detail = body.join('\n');
  if (errors.length) return `FAIL: ${errors.length} lint error(s)${errorLines}\n${detail}${warningLines}`;
  if (tests?.failed) return `FAIL: ${tests.failed} test(s) failed\n${detail}${warningLines}`;
  if (tests?.notRun) {
    const why = `the app page loaded, but its tests could not run: the Agent's own checker did not load its test page (${clipChars(String(tests.notRun), 300)}).`;
    if (bad.length) return `NOT CLEAN: findings below. Its tests did not run either: the Agent's own checker did not load its test page (${clipChars(String(tests.notRun), 300)}).\n${detail}${warningLines}`;
    return `NOT VERIFIED: ${why} ${NOT_RUN_NOTE}\n${detail}${warningLines}`;
  }
  if (r.ok && !bad.length) return `${VERIFY_PASS}\n${detail}${warningLines}`;
  return `NOT CLEAN: findings below\n${detail}${warningLines}`;
}

async function verify(slug, signal) {
  forget(slug); // read every file afresh
  const [lint, run] = await Promise.all([
    lintDraft(slug).catch(() => null),
    runChecks(slug, signal).then((r) => ({ r }), (e) => ({ e })),
  ]);
  return verdictFor(lint, run);
}

const need = (a, ...names) => { for (const n of names) if (typeof a[n] !== 'string') throw new Error(`Missing argument: ${n}`); };

// A path of this app that does not exist: the answer names up to three similar paths, from the staged file list.
async function missingApp(slug, path, err) {
  const f = await dev('files', { slug }).catch(() => null);
  if (!f || f.files.some((x) => x.path === path)) throw err;
  const near = similarPaths(path, f.files.map((x) => x.path));
  throw new Error(`No such file in this app: ${path}.${near.length ? ` Similar: ${near.join(', ')}.` : ''} List them with app_files.`);
}

// The staged text of a file, page by page, or null when this app has no such file.
async function appText(slug, path) {
  const page = async (offset, limit) => {
    const r = await dev('read', { slug, path, offset, limit });
    return { data: String(r.data ?? ''), truncated: !!r.truncated };
  };
  try { return await readWhole(page); } catch (e) {
    const f = await dev('files', { slug }).catch(() => null);
    if (f && !f.files.some((x) => x.path === path)) return null;
    throw e;
  }
}

// What app_edit saves through. The snapshot for Undo is taken just before the first save, as app_write does.
const appIO = (slug) => ({
  read: (path) => appText(slug, path),
  write: async (path, content) => { await beforeWrite(slug, path); return dev('write', { slug, path, content }); },
  exact: async (path, oldText, newText, replaceAll) => {
    await beforeWrite(slug, path);
    return (await dev('edit', { slug, path, oldText, newText, replaceAll })).replacements;
  },
});

export const DEV_EXEC = {
  app_files: async (a, slug) => {
    const r = await dev('files', { slug });
    return r.files.length ? listed(r.files.map((f) => `${f.path}  ${f.size} B  ${f.state}`), { what: 'files' }) : '(no files)';
  },
  app_read: async (a, slug) => {
    need(a, 'path');
    const start = readStart(a.offset);
    const r = await dev('read', { slug, path: a.path, offset: start, limit: readLimit(a.limit) }).catch((e) => missingApp(slug, a.path, e));
    return formatPage({ data: String(r.data ?? ''), truncated: r.truncated, totalLines: r.totalLines }, start, r.staged ? ', staged version' : '');
  },
  app_grep: async (a, slug) => {
    need(a, 'pattern');
    const max = searchMax(a.max_results);
    const args = { slug, pattern: a.pattern, regex: !!a.regex, ignoreCase: !!a.ignore_case, maxResults: max };
    if (a.glob) args.glob = a.glob;
    if (a.context) args.context = Math.min(Math.max(Number(a.context), 0), 5);
    const r = await dev('grep', args);
    return formatMatches(r, { pattern: a.pattern, regex: !!a.regex, ignoreCase: !!a.ignore_case, max });
  },
  todo: async (a) => todoReport(checkTodos(a.todos)),
  app_glob: async (a, slug) => {
    need(a, 'pattern');
    const max = globMax(a.max_results);
    return pathsText(await dev('glob', { slug, pattern: a.pattern, maxResults: max }), max);
  },
  app_write: async (a, slug) => {
    need(a, 'path', 'content');
    await beforeWrite(slug, a.path);
    const r = await dev('write', { slug, path: a.path, content: a.content });
    refreshSoon(slug);
    return `${r.created ? 'Created' : 'Updated'} ${r.path} (${r.bytes} bytes), staged.${await lintNote(slug, r.path)}`;
  },
  app_edit: async (a, slug) => {
    need(a, 'path');
    const r = await runEdit(appIO(slug), a.path, a, 'app_write');
    refreshSoon(slug);
    return `${editSummary(a.path, r)}, staged.${await lintNote(slug, a.path)}`;
  },
  app_delete: async (a, slug) => {
    need(a, 'path');
    await beforeWrite(slug, a.path);
    await dev('delete', { slug, path: a.path });
    refreshSoon(slug);
    return `Deleted ${a.path} (staged).`;
  },
  app_diff: async (a, slug) => {
    const r = await dev('staged', { slug });
    if (!r.changes.length) return 'No staged changes.';
    const text = r.changes.map((c) => `${c.state} ${c.path} (+${c.added} -${c.removed})\n${c.diff}`).join('\n\n') + (r.truncated ? '\n[more changes not shown by the launcher]' : '');
    return fit(text, 'Use app_read on the changed files to see the rest.');
  },
  app_lint: async (a, slug) => {
    const r = await lintDraft(slug);
    if (!r.findings.length) return 'Lint clean: no errors, no warnings.';
    const more = r.truncated ? '\n[more findings not shown by the launcher]' : '';
    return fit(`${r.errors} error(s), ${r.warnings} warning(s)\n${listed(r.findings.map(lineOf), { what: 'findings', more: 'Fix the first ones and run app_lint again.' })}${more}`);
  },
  app_verify: async (a, slug, signal) => fit(await verify(slug, signal)),
  app_debug: async (a, slug) => {
    const list = previewFindings(slug);
    if (!list.length) return 'Nothing recorded: the last Preview had no errors, or this app was not previewed since the agent was opened.';
    const { rows, cut } = tailRows(list.map((x) => `${new Date(x.at).toISOString().slice(11, 19)} ${findingLine(x)}`));
    return `${list.length} entr${list.length === 1 ? 'y' : 'ies'}:${cut ? `\n[${cut} older entries not shown]` : ''}\n${rows.join('\n')}`;
  },
  docs_read: async (a) => docsRead(a),
  web_fetch: (a) => EXEC.web_fetch(a),
  notify: (a) => EXEC.notify(a),
};
