// The apps.develop bridge, in one place: every call goes through dev() so refusals read the same everywhere, plus the
// staged-changes store the proposal bar paints. A finished turn applies its changes by itself (autoApply); the model has
// no tool for apply, undo, preview or discard. An apply that adds a permission must start from a real tap.
import { call } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { emit } from './state.js?v=23';
import * as U from './undo.js?v=23';
import { forget } from './draft.js?v=23';
import { lintDraft } from './lint.js?v=23';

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
};
export const dev = (method, args = {}) => CALLS[method](args);

/** slug -> { changes, truncated }. The bar shows when changes.length > 0. */
export const staged = new Map();
/** slug -> why its staged changes were not applied by themselves, shown on the bar. */
export const held = new Map();
/** slug -> ids of the applies that can still be undone, newest first (undo.js keeps them). */
const history = new Map();
export const undoable = (slug) => history.get(slug) || [];
let timer = 0;

export async function refreshStaged(slug) {
  history.set(slug, await U.ids(slug));
  try {
    const r = await dev('staged', { slug });
    staged.set(slug, { changes: r.changes || [], truncated: !!r.truncated });
  } catch (e) { staged.set(slug, { changes: [], truncated: false }); }
  emit();
}

/** Refreshes soon, at most once per 400 ms, so a run of writes costs one staged call. */
export function refreshSoon(slug) {
  clearTimeout(timer);
  timer = setTimeout(() => refreshStaged(slug), 400);
}

export const stagedFor = (slug) => staged.get(slug)?.changes || [];

/** Applies and keeps what is needed to undo it: the launcher's answer, plus `id` when it can be undone. */
async function applyTracked(slug) {
  const { changes } = await dev('staged', { slug });
  const r = await dev('apply', { slug });
  forget(slug);
  return r.applied ? { ...r, id: await U.record(dev, slug, changes) } : r;
}

/** Before a tool changes a staged file: see undo.js. */
export async function beforeWrite(slug, path) {
  await U.noteBefore(dev, slug, path);
  forget(slug, path);
}

/**
 * Puts a finished turn's changes live. `problem` says why they must wait instead; so do lint errors and a change the
 * launcher wants the user to confirm (a new permission). Returns the launcher's answer when they went live, else null.
 */
export async function autoApply(slug, problem, signal) {
  held.delete(slug);
  let done = null;
  try {
    const why = problem || ((await lintDraft(slug)).findings.some((f) => f.severity === 'error') ? 'The checks found errors.' : '');
    if (signal.aborted) return null;
    if (why) held.set(slug, why);
    else {
      const r = await applyTracked(slug);
      if (r.applied) done = r;
    }
  } catch (e) {
    held.set(slug, /adds a permission/i.test(e?.message || '') ? 'It adds a permission, so it needs your OK.' : e?.code === 'denied' || e?.code === 'unavailable' ? 'It needs your OK.' : explain(e));
  } finally { await refreshStaged(slug); }
  return done;
}

/** Undoes one apply and every later one of that app. True when it worked. */
export const undoNow = (slug, id) => U.undo(dev, slug, id).then(() => { toast('Undone'); return true; }, (e) => { toast(explain(e), { tone: 'error' }); return false; })
  .then(async (ok) => { forget(slug); await refreshStaged(slug); return ok; });

// The tap actions, called straight from a click handler.
export function applyNow(slug) {
  return applyTracked(slug).then(async (r) => {
    if (r.applied) held.delete(slug);
    await refreshStaged(slug);
    if (!r.applied) { toast('Nothing was applied'); return r; }
    toast(`Applied ${r.changes} change${r.changes === 1 ? '' : 's'}`);
    if (r.newCapabilities?.length) toast(`New permissions are asked when ${slug} first uses them`);
    return r;
  }).catch((e) => { toast(explain(e), { tone: 'error' }); refreshStaged(slug); });
}

export async function discardNow(slug) {
  try { await dev('discard', { slug }); forget(slug); held.delete(slug); await U.forgetBefore(slug); } catch (e) { toast(explain(e), { tone: 'error' }); }
  await refreshStaged(slug);
}
