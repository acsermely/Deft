// The apps.develop bridge, in one place: every call goes through dev() so refusals read the same everywhere, plus the
// staged-changes store the proposal bar paints. A finished turn applies its changes by itself (autoApply); the model has
// no tool for apply, undo, preview or discard. What must wait for a tap on the bar instead: hold.js.
import { call, supports } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { emit } from './state.js?v=38';
import * as U from './undo.js?v=38';
import { forget } from './draft.js?v=38';
import { lintDraft } from './lint.js?v=38';
import { whyHold, WEB } from './hold.js?v=38';

/** Slugs are 1-40 characters of a-z 0-9 and dashes (the bridge checks again and answers invalid_args). */
export const SLUG = /^[a-z0-9-]{1,40}$/;
export const SLUG_HINT = 'Lowercase letters, digits and dashes, up to 40.';

/** A readable message for a bridge error. */
export function explain(e) {
  const m = e?.message || 'Something went wrong.';
  if (e?.code === 'denied') return /tap/i.test(m) ? 'That needs a tap on the button. Try again.' : 'Not allowed. Allow "Build apps" for this app, then try again.';
  if (e?.code === 'unavailable') return 'Building apps is not available in this launcher.';
  if (e?.code === 'cancelled') return 'Cancelled.';
  return m;
}

// Literal call names, so lint can check each against the bridge catalog.
const CALLS = {
  list: (a) => call('develop.list', a),
  create: (a) => call('develop.create', a),
  'import': (a) => call('develop.import', a),
  importAccess: (a) => call('develop.importAccess', a),
  allowImport: (a) => call('develop.allowImport', a),
  files: (a) => call('develop.files', a),
  read: (a) => call('develop.read', a),
  grep: (a) => call('develop.grep', a),
  glob: (a) => call('develop.glob', a),
  write: (a) => call('develop.write', a),
  edit: (a) => call('develop.edit', a),
  'delete': (a) => call('develop.delete', a),
  staged: (a) => call('develop.staged', a),
  discard: (a) => call('develop.discard', a),
  apply: (a) => call('develop.apply', a),
  logs: (a) => call('develop.logs', a),
  open: (a) => call('develop.open', a),
};
export const dev = (method, args = {}) => CALLS[method](args);
/** Whether this launcher can read the errors of the live app (develop.logs); an older one or the desktop cannot. */
export const hasLogs = () => supports('develop.logs');
/** slug -> when its changes last went live on this phone (epoch ms), so app_debug can ask for the errors since then. */
const appliedAt = new Map();
export const appliedSince = (slug) => appliedAt.get(slug);

/** slug -> { changes, truncated, web }; web: a web page was read before they were made. The bar shows when changes.length > 0. */
export const staged = new Map();
/** slug -> why its staged changes were not applied by themselves, shown on the bar. undo.js stores it. */
export const held = new Map();
function hold(slug, why) {
  if (why) held.set(slug, why); else held.delete(slug);
  return U.setHeld(slug, why);
}
/** slug -> ids of the applies that can still be undone, newest first (undo.js keeps them). */
const history = new Map();
export const undoable = (slug) => history.get(slug) || [];
const timers = new Map();
export const markWeb = U.markWeb;

export async function refreshStaged(slug) {
  history.set(slug, await U.ids(slug));
  const why = await U.heldFor(slug);
  if (why) held.set(slug, why); else held.delete(slug);
  try {
    const r = await dev('staged', { slug });
    staged.set(slug, { changes: r.changes || [], truncated: !!r.truncated, web: await U.fromWeb(slug) });
  } catch (e) { staged.set(slug, { changes: [], truncated: false }); }
  emit();
}

/** After a write: what the changes waited for no longer describes them, and the end of the turn decides again. Refreshes the app soon, at most once per 400 ms, so a run of writes costs one staged call. */
export function refreshSoon(slug) {
  hold(slug, '');
  clearTimeout(timers.get(slug));
  timers.set(slug, setTimeout(() => { timers.delete(slug); refreshStaged(slug); }, 400));
}

export const stagedFor = (slug) => staged.get(slug)?.changes || [];

/** Applies and keeps what is needed to undo it: the launcher's answer, plus `id` when it can be undone. */
async function applyTracked(slug) {
  const { changes } = await dev('staged', { slug });
  const r = await dev('apply', { slug });
  forget(slug);
  if (r.applied) appliedAt.set(slug, Date.now());
  return r.applied ? { ...r, id: await U.record(dev, slug, changes) } : r;
}

/** Before a tool changes a staged file: see undo.js. */
export async function beforeWrite(slug, path) {
  await U.noteBefore(dev, slug, path);
  forget(slug, path);
}

async function whyWait(slug, problem) {
  const why = problem || ((await lintDraft(slug)).findings.some((f) => f.severity === 'error') ? 'The checks found errors.' : '');
  const path = 'manifest.json';
  return whyHold(await U.liveText(dev, slug, path), (await dev('read', { slug, path })).data, await U.fromWeb(slug), why);
}

/**
 * Puts a finished turn's changes live. `problem` says why they must wait instead; so do lint errors and what hold.js
 * names. Returns the launcher's answer when they went live, else null.
 */
export async function autoApply(slug, problem, signal) {
  let done = null;
  try {
    const why = await whyWait(slug, problem);
    if (signal.aborted) return null;
    await hold(slug, why);
    if (why) return null;
    const r = await applyTracked(slug);
    if (r.applied) done = r;
  } catch (e) {
    const why = e?.code === 'denied' || e?.code === 'unavailable' ? 'It needs your OK.' : explain(e);
    await hold(slug, (await U.fromWeb(slug)) ? `${why} ${WEB}` : why);
  } finally { await refreshStaged(slug); }
  return done;
}

/** Undoes one apply and every later one of that app. True when it worked. */
export const undoNow = (slug, id) => U.undo(dev, slug, id).then(() => { toast('Undone'); return true; }, (e) => { toast(explain(e), { tone: 'error' }); return false; })
  .then(async (ok) => { forget(slug); await refreshStaged(slug); return ok; });

// The tap actions, called straight from a click handler.
export function applyNow(slug) {
  return applyTracked(slug).then(async (r) => {
    await refreshStaged(slug);
    if (!r.applied) { toast('Nothing was applied'); return r; }
    toast(`Applied ${r.changes} change${r.changes === 1 ? '' : 's'}`);
    return r;
  }).catch((e) => { toast(explain(e), { tone: 'error' }); refreshStaged(slug); });
}

/** Leaves for the live app, as a tap on the home screen does. False when it did not open, also because the user cancelled its permission screen (an older launcher does not say). */
export const openApp = (slug) => dev('open', { slug }).then((r) => r?.opened !== false, (e) => { toast(explain(e), { tone: 'error' }); return false; });

export async function discardNow(slug) {
  try { await dev('discard', { slug }); forget(slug); await U.forgetBefore(slug); } catch (e) { toast(explain(e), { tone: 'error' }); }
  await refreshStaged(slug);
}
