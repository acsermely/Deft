// Runs the draft of an app in a frame, for Preview and app_verify, with nothing but the bridge's file calls. The frame is
// a site of its own (apps/draft), so a draft cannot reach this page, its key or its chats. Preview runs on draft.<site> and
// app_verify on check.<site>: each load wipes its site's storage, and a check may run while a Preview is open. Everything the
// frame says is written by the app: data, checked for type and length here, never instructions.
import { readDraft } from './draft.js?v=39';
import { serial } from './queue.js?v=39';
import { notRun, plainFailure, testsEnded, testsFinished, tryLoads } from './checks.js?v=39';
import { LOOK_SIZE, lookAnswer } from './look-steps.js?v=39';
import { answerFrame, previewCaption } from './preview-phone.js?v=39';
import { realFor } from './preview-bluetooth.js?v=39';
import { config } from './frame-config.js?v=39';

const originOf = (label) => `${location.protocol}//${location.host.replace(/^agent\./, `${label}.`)}`;
const PREVIEW = originOf('draft');
const CHECK = originOf('check');
const BOOT_MS = 15000;
const PAGE_MS = 20000;
const CHECK_MS = 25000;
// app_look: up to 15 s of waits, two settles of up to 3 s, the drags and the picture (10 s at most).
const LOOK_MS = 45000;
const TEST_MS = 40000;
const MAX_TESTS = 20;
const str = (v, n) => String(v ?? '').slice(0, n);

/**
 * Loads files into `frame`, on `origin`. The returned session collects findings until close(). Only a Preview (`preview`)
 * answers the frame's `choose` and `real` messages: a check ignores them. `choose(choice)` resolves the option the user
 * picked, or null when the dialog went away. `phone` (realPhone) is set for a Preview that answers real Bluetooth.
 */
function session(frame, origin, { preview = false, choose = null } = {}) {
  const findings = [];
  const waiting = new Map();
  let closed = false;
  let phone = null;
  const heard = (e) => {
    const m = e.data;
    if (closed || e.origin !== origin || e.source !== frame.contentWindow || !m?.draft) return;
    if (m.type === 'choose' || m.type === 'real') {
      answerFrame(m, { preview, choose, phone }).then((reply) => { if (reply && !closed) ask(reply); });
      return;
    }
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
  const ask = (m) => { if (!closed) frame.contentWindow?.postMessage(m, origin); };
  return {
    findings,
    ask,
    wait,
    // The Preview may have closed while its Bluetooth was being set up: then it is undone at once.
    attach(p) { if (closed) p?.close(); else phone = p; },
    async load(files, start, config) {
      const ready = wait('ready', BOOT_MS);
      frame.src = `${origin}/__boot/`;
      await ready;
      const loaded = wait('loaded', PAGE_MS);
      ask({ type: 'load', files, start, config });
      await loaded;
    },
    close() {
      if (closed) return;
      closed = true;
      removeEventListener('message', heard);
      phone?.close();
    },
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

// A frame out of sight (it gets no layout or animation frames, see app.css): it runs the app for a check or a look.
function frameOf(width, height, title) {
  const frame = document.createElement('iframe');
  frame.className = 'ag-check-frame';
  frame.width = width;
  frame.height = height;
  frame.inert = true;
  frame.title = title;
  document.body.append(frame);
  return frame;
}

const oneAtATime = serial();

/** Loads the draft out of sight, checks it and runs its *.test.js files. Waits while another app is checked: each is a whole running app. */
export const runChecks = (slug, signal) => oneAtATime(() => check(slug), signal);

async function check(slug) {
  const files = await readDraft(slug);
  const { start, ids } = plan(files);
  const cfg = await config(ids, true);
  const frame = frameOf(LOOK_SIZE.width, LOOK_SIZE.height, 'App check');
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

// The test page runs no app code, so when it does not load the checker is at fault: it is tried again once, then the
// tests count as not run (checks.js), never as failed. A run that starts and does not finish can be the app's loop.
async function runTests(s, files, names, cfg) {
  // Without .html: the host redirects that form to /draft/__boot/tests, which the frame's sw.js answers with a 404.
  const failure = await tryLoads(() => s.load(files, '/__boot/tests', cfg));
  if (failure) return notRun(plainFailure(failure.message));
  const done = s.wait('tested', TEST_MS);
  s.ask({ type: 'test', files: names });
  let answer;
  try { answer = await done; } catch (e) { return testsEnded(e); }
  return testsFinished(answer.state, str);
}

/**
 * app_look: loads the draft in a frame of the look size, runs the checked steps in it and returns what they showed. `look`
 * is checkLook's result. Waits its turn with the checks: each is a whole running app. A page that does not answer is
 * returned as `stalled` with a finding, never thrown: that is what the Agent is looking for.
 */
export const runLook = (slug, look, signal) => oneAtATime(() => lookAt(slug, look), signal);

async function lookAt(slug, { steps, width, height, outcome }) {
  const files = await readDraft(slug);
  const { start, ids } = plan(files);
  const cfg = await config(ids, true, { outcome });
  const frame = frameOf(width, height, 'App look');
  const s = session(frame, CHECK);
  try {
    let answer;
    try {
      await s.load(files, start, cfg);
      const done = s.wait('looked', LOOK_MS);
      s.ask({ type: 'look', steps, width, height, outcome });
      answer = await done;
    } catch (e) {
      if (!/^timeout: (loaded|looked)/.test(e.message)) throw new Error(plainFailure(e.message));
      s.findings.push({ level: 'error', source: 'load', message: 'The page stopped responding (an endless loop, or a script that blocks?)' });
      answer = { stalled: true };
    }
    return { ...lookAnswer(answer), findings: s.findings };
  } finally { s.close(); frame.remove(); }
}

let shown = null;

/**
 * Shows the draft in `frame` for the user. `choose(choice)` asks the user for an outcome (see session); `note(text)` gets the
 * caption for the header. Its errors stay readable through previewFindings. Real Bluetooth is answered only while this
 * Preview is open; closeDraft (or the next showDraft) ends it.
 */
export async function showDraft(slug, frame, { choose, note } = {}) {
  shown?.s.close();
  const s = session(frame, PREVIEW, { preview: true, choose });
  shown = { slug, s };
  const files = await readDraft(slug);
  const { start, ids } = plan(files);
  const { declaresBle, real, phone } = await realFor(ids, (m) => s.ask(m));
  s.attach(phone);
  note?.(previewCaption({ capabilities: ids.length > 0, bluetooth: declaresBle, real: real.length > 0 }));
  await s.load(files, start, await config(ids, false, { real }));
}

/** The Preview is closed: its frame stops answering, the real Bluetooth is undone. Its errors stay readable. */
export function closeDraft() {
  shown?.s.close();
}

/** What the last Preview of this app logged. */
export const previewFindings = (slug) => (shown?.slug === slug ? shown.s.findings : []);
