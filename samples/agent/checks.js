// What the Agent's checks report, as plain data: the lint findings the Agent shows, and the outcome of a test run. A test page
// that never loads is the checker's fault, not a failed test: it is reported as NOT RUN with a reason, and develop-tools.js
// says so to the model. Only a test that runs past its time limit is a failure, since an endless loop can be in the app's own
// code. Pure, so scripts/agent-tools.test.ts checks it without a browser.

// FL502 (a file over 80 or 200 lines) is for people reading the code. The Agent split files to meet it, several times per
// app, so the Agent's own checks leave it out. A file is still split when its topic calls for it.
export const AGENT_SKIPS = new Set(['FL502']);

/** The lint findings the Agent sees: the linter's, minus the rules in AGENT_SKIPS. */
export const forAgent = (findings) => findings.filter((f) => !AGENT_SKIPS.has(f.id));

/** Runs `load` up to TEST_PAGE_TRIES times. Resolves to null once one try loads, else to the last failure. */
export async function tryLoads(load, tries = TEST_PAGE_TRIES) {
  let failure = null;
  for (let attempt = 0; attempt < tries; attempt++) {
    try { await load(); return null; } catch (e) { failure = e; }
  }
  return failure;
}

/** How many times the test page is loaded before its tests count as not run. */
export const TEST_PAGE_TRIES = 2;

/** The failure line for a test run that started and did not finish: it can be an endless loop, so it stays a failure. */
export const TESTS_UNFINISHED = 'the tests did not finish within 40 seconds (an endless loop in a test or in the code it calls?)';

/** A checker step's failure message, in plain words. Anything else is passed on as it is. */
export function plainFailure(message) {
  const m = String(message ?? '');
  if (/^timeout: ready/.test(m)) return "the Agent's checker frame did not start within 15 seconds";
  if (/^timeout: loaded/.test(m)) return 'the page did not finish loading within 20 seconds';
  if (/^timeout: inspected/.test(m)) return 'the rendered page was not read within 25 seconds';
  return m;
}

/** The test run when its tests could not run at all. `reason` is in plain words. */
export const notRun = (reason) => ({ passed: 0, failed: 0, results: [], notRun: reason });

/** The test run from what the test page reported (`state`, null when the runner sent none). `str(value, max)` cuts a string. */
export function testsFinished(state, str = (v, n) => String(v ?? '').slice(0, n)) {
  if (!state) return notRun('the test runner did not load');
  const results = [];
  for (const f of state.files || []) if (f.error) results.push({ name: `${str(f.file, 200)} did not load`, ok: false, message: str(f.error, 400) });
  for (const r of state.results || []) results.push({ name: `${str(r.file, 200)} › ${str(r.name, 120)}`, ok: r.ok === true, message: r.ok === true ? undefined : str(r.error || 'did not finish', 400) });
  const failed = results.filter((r) => !r.ok).length;
  return { passed: results.length - failed, failed, results };
}

/** The test run when waiting for the test page's answer ended with `error` (a timeout, or the frame failing). */
export function testsEnded(error) {
  if (/^timeout: tested/.test(String(error?.message))) return { passed: 0, failed: 1, results: [{ name: 'run', ok: false, message: TESTS_UNFINISHED }] };
  return notRun(plainFailure(error?.message));
}
