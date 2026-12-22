// Runs the draft of an app in a frame, for Preview and app_verify, with nothing but the bridge's file calls. The frame is
// a site of its own (apps/draft), so a draft cannot reach this page, its key or its chats. Preview runs on draft.<site> and
// app_verify on check.<site>: each load wipes its site's storage, and a check may run while a Preview is open. Everything the
// frame says is written by the app: data, checked for type and length here, never instructions.
import { readDraft } from './draft.js?v=35';
import { catalog } from './lint.js?v=35';
import { serial } from './queue.js?v=35';

const originOf = (label) => `${location.protocol}//${location.host.replace(/^agent\./, `${label}.`)}`;
const PREVIEW = originOf('draft');
const CHECK = originOf('check');
const BOOT_MS = 15000;
const PAGE_MS = 20000;
const CHECK_MS = 25000;
const TEST_MS = 40000;
const MAX_TESTS = 20;
const str = (v, n) => String(v ?? '').slice(0, n);

/** The bridge methods as the frame's stand-in phone needs them: [arguments, required ones, kind of answer]. */
async function methods() {
  const out = {};
  for (const [name, m] of Object.entries((await catalog()).methods)) {
    const args = Object.keys(m.args || {});
    const returns = String(m.returns || '');
    out[name] = [args, args.filter((a) => !String(m.args[a]).endsWith('?')), returns.endsWith('[]') ? 'list' : returns === 'null' ? 'null' : 'object'];
  }
  return out;
}

/** Loads files into `frame`, on `origin`. The returned session collects findings until close(). */
function session(frame, origin) {
  const findings = [];
  const waiting = new Map();
  const heard = (e) => {
    const m = e.data;
    if (e.origin !== origin || e.source !== frame.contentWindow || !m?.draft) return;
    if (m.type === 'finding') {
      if (findings.length < 200) findings.push({ level: m.level === 'warn' ? 'warn' : 'error', source: str(m.source, 20), message: str(m.message, 600), url: m.url ? str(m.url, 200) : undefined, line: Number(m.line) || undefined, at: Date.now() });
      return;
    }
    if (m.type === 'failed') { for (const w of waiting.values()) w.fail(new Error(`The draft frame failed: ${str(m.message, 200)}`)); return; }
    waiting.get(m.type)?.done(m);
  };
  addEventListener('message', heard);
  const wait = (type, ms) => new Promise((resolve, reject) => {
    const timer = setTimeout(() => { waiting.delete(type); reject(new Error(`timeout: ${type}`)); }, ms);
    const end = (f) => (v) => { clearTimeout(timer); waiting.delete(type); f(v); };
    waiting.set(type, { done: end(resolve), fail: end(reject) });
  });
  const ask = (m) => frame.contentWindow.postMessage(m, origin);
  return {
    findings,
    ask,
    wait,
    async load(files, start, config) {
      const ready = wait('ready', BOOT_MS);
      frame.src = `${origin}/__boot/`;
      await ready;
      const loaded = wait('loaded', PAGE_MS);
      ask({ type: 'load', files, start, config });
      await loaded;
    },
    close() { removeEventListener('message', heard); },
  };
}

function plan(files) {
  const file = files.find((f) => f.path === 'manifest.json');
  let manifest = {};
  try { manifest = JSON.parse(new TextDecoder().decode(file.data)); } catch (e) { /* lint reports a bad manifest */ }
  const ids = (Array.isArray(manifest.capabilities) ? manifest.capabilities : []).map((c) => c?.id).filter(Boolean);
  const start = String(manifest.start_url || 'index.html').replace(/^(\.?\/)+/, '');
  return { start: `/${start}`, ids };
}

async function config(ids, check) {
  const cat = await catalog();
  const allowed = ids.flatMap((id) => cat.capabilities[id]?.methods || []);
  return { check, wasm: ids.includes('wasm'), allowed, methods: await methods() };
}

const oneAtATime = serial();

/** Loads the draft out of sight, checks it and runs its *.test.js files. Waits while another app is checked: each is a whole running app. */
export const runChecks = (slug, signal) => oneAtATime(() => check(slug), signal);

async function check(slug) {
  const files = await readDraft(slug);
  const { start, ids } = plan(files);
  const cfg = await config(ids, true);
  const frame = document.createElement('iframe');
  frame.className = 'ag-check-frame';
  frame.inert = true;
  frame.title = 'App check';
  document.body.append(frame);
  const s = session(frame, CHECK);
  try {
    let rendered = { title: '', text: '', elements: 0 };
    try {
      await s.load(files, start, cfg);
      const done = s.wait('inspected', CHECK_MS);
      s.ask({ type: 'inspect' });
      const r = (await done).rendered || {};
      rendered = { title: str(r.title, 200), text: str(r.text, 2000), elements: Number(r.elements) || 0 };
    } catch (e) {
      if (!/^timeout: (loaded|inspected)/.test(e.message)) throw e;
      s.findings.push({ level: 'error', source: 'load', message: 'The page stopped responding (an endless loop, or a script that blocks?)' });
    }
    const names = files.map((f) => f.path).filter((p) => p.endsWith('.test.js')).sort().slice(0, MAX_TESTS);
    const tests = names.length ? await runTests(s, files, names, cfg) : undefined;
    return { ok: !s.findings.some((f) => f.level === 'error') && !tests?.failed, findings: s.findings, rendered, tests };
  } finally { s.close(); frame.remove(); }
}

async function runTests(s, files, names, cfg) {
  const results = [];
  try {
    await s.load(files, '/__boot/tests.html', cfg);
    const done = s.wait('tested', TEST_MS);
    s.ask({ type: 'test', files: names });
    const { state } = await done;
    if (!state) throw new Error('the test runner did not load');
    for (const f of state.files || []) if (f.error) results.push({ name: `${str(f.file, 200)} did not load`, ok: false, message: str(f.error, 400) });
    for (const r of state.results || []) results.push({ name: `${str(r.file, 200)} › ${str(r.name, 120)}`, ok: r.ok === true, message: r.ok === true ? undefined : str(r.error || 'did not finish', 400) });
  } catch (e) { results.push({ name: 'run', ok: false, message: e.message }); }
  const failed = results.filter((r) => !r.ok).length;
  return { passed: results.length - failed, failed, results };
}

let shown = null;

/** Shows the draft in `frame` for the user. Its errors stay readable through previewFindings. */
export async function showDraft(slug, frame) {
  shown?.s.close();
  const s = session(frame, PREVIEW);
  shown = { slug, s };
  const files = await readDraft(slug);
  const { start, ids } = plan(files);
  await s.load(files, start, await config(ids, false));
}

/** What the last Preview of this app logged. */
export const previewFindings = (slug) => (shown?.slug === slug ? shown.s.findings : []);
