// Lints a draft in this page with the same linter the launcher and developers run (barebone-lint.js). It works in a
// worker, so a large app does not freeze the chat. scripts/build-samples-site.ts puts the linter and the bridge catalog here.
import { readDraft } from './draft.js?v=38';
import { serial } from './queue.js?v=38';
import { forAgent } from './checks.js?v=38';

const TEXT = /\.(js|html|htm|css|json|svg|md|txt)$/;
const MAX_TEXT = 512 * 1024;
const MAX_FINDINGS = 200;
const LIMIT_MS = 15000;
let known = null;
let worker = null;
let n = 0;

/** The bridge catalog of the build this site was made with. */
export const catalog = () => (known ||= fetch('./bridge-catalog.json').then((r) => { if (!r.ok) throw new Error('The bridge catalog did not load.'); return r.json(); }).catch((e) => { known = null; throw e; }));

// One at a time: the time limit is for one run, and running over it takes the worker away from everyone.
const oneAtATime = serial();
const run = (input) => oneAtATime(() => lint(input));

function lint(input) {
  worker ||= new Worker('./lint-worker.js?v=38');
  const w = worker;
  const id = ++n;
  return new Promise((resolve, reject) => {
    const stop = (f, v) => { clearTimeout(timer); w.removeEventListener('message', heard); w.removeEventListener('error', broke); f(v); };
    const drop = (message) => { w.terminate(); if (worker === w) worker = null; stop(reject, new Error(message)); };
    const heard = (e) => { if (e.data.id === id) { if (e.data.error) stop(reject, new Error(e.data.error)); else stop(resolve, e.data.findings); } };
    const broke = () => drop('The linter did not load.');
    const timer = setTimeout(() => drop('The linter took too long.'), LIMIT_MS);
    w.addEventListener('message', heard);
    w.addEventListener('error', broke);
    w.postMessage({ id, input });
  });
}

/** { errors, warnings, findings: [{ path, line, col, id, severity, message }], truncated } for the whole draft. */
export async function lintDraft(slug) {
  const files = {};
  for (const { path, data } of await readDraft(slug)) {
    if (path.endsWith('.wasm')) files[path] = ''; // the rules only need to know it is there
    else if (TEXT.test(path) && data.length <= MAX_TEXT) files[path] = new TextDecoder().decode(data);
  }
  const all = forAgent(await run({ files, profile: 'app', catalog: await catalog() })).map((f) => ({ ...f, severity: f.severity === 'error' ? 'error' : 'warn' }))
    .sort((a, b) => (a.severity === b.severity ? 0 : a.severity === 'error' ? -1 : 1));
  const errors = all.filter((f) => f.severity === 'error').length;
  return { errors, warnings: all.length - errors, findings: all.slice(0, MAX_FINDINGS), truncated: all.length > MAX_FINDINGS };
}
