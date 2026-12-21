// The test page's one script (see test.js). The page that hosts it calls __bareboneTestRun(files, filter) and polls
// window.__bareboneTestState until done. Each file is imported (same origin), then its tests run one by one with a
// per-test timeout, so a hung test still leaves the others' results.
import { tests } from '/_barebone/v1/test.js';

const TEST_MS = 3000;
const MAX_RESULTS = 200;
const state = { done: false, results: [], files: [] };
self.__bareboneTestState = state;

const msg = (e) => String((e && e.message) || e).slice(0, 400);
// The first stack frame inside the app (not the runtime), so a failure points at the line that threw.
const where = (e) => {
  const lines = String((e && e.stack) || '').split('\n');
  const hit = lines.find((l) => l.includes(location.origin) && !l.includes('/_barebone/v1/'));
  return hit ? hit.trim().replace(location.origin + '/', '').slice(0, 160) : '';
};

self.__bareboneTestRun = async (files, filter) => {
  for (const file of files) {
    self.__bareboneTestFile = file;
    const before = tests.length;
    try {
      await import('/' + file);
      state.files.push({ file, count: tests.length - before });
    } catch (e) {
      state.files.push({ file, error: msg(e), at: where(e) });
    }
  }
  const pick = tests.filter((t) => !filter || t.name.toLowerCase().includes(String(filter).toLowerCase()));
  for (const t of pick) {
    if (state.results.length >= MAX_RESULTS) { state.more = pick.length - MAX_RESULTS; break; }
    const r = { name: t.name, file: t.file, ok: false, ms: 0 };
    state.results.push(r);
    const t0 = performance.now();
    let timer;
    try {
      await Promise.race([
        Promise.resolve().then(t.fn),
        new Promise((_, no) => { timer = setTimeout(() => no(new Error(`timed out after ${TEST_MS / 1000} s`)), TEST_MS); }),
      ]);
      r.ok = true;
    } catch (e) {
      r.error = msg(e);
      r.at = where(e);
    } finally {
      clearTimeout(timer);
      r.ms = Math.round(performance.now() - t0);
    }
  }
  state.done = true;
};
