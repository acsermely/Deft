// The apps.develop bridge, in one place: every call goes through dev() so refusals read the same everywhere, plus the
// staged-changes store the proposal bar paints. Apply, preview and discard are UI-only: the model has no tool for them,
// because develop.apply and develop.preview must start from a real tap (the click handler calls them directly).
import { call } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { emit } from './state.js?v=19';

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
  lint: (a) => call('develop.lint', a),
  verify: (a) => call('develop.verify', a),
  debug: (a) => call('develop.debug', a),
  preview: (a) => call('develop.preview', a),
  apply: (a) => call('develop.apply', a),
};
export const dev = (method, args = {}) => CALLS[method](args);

/** slug -> { changes, truncated }. The bar shows when changes.length > 0. */
export const staged = new Map();
let timer = 0;

export async function refreshStaged(slug) {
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

// The tap actions. Each calls the bridge first thing in the click handler, before any await.
export function applyNow(slug) {
  return dev('apply', { slug }).then(async (r) => {
    await refreshStaged(slug);
    if (!r.applied) { toast('Nothing was applied'); return r; }
    toast(`Applied ${r.changes} change${r.changes === 1 ? '' : 's'}`);
    if (r.newCapabilities?.length) toast(`New permissions are asked when ${slug} first uses them`);
    return r;
  }).catch((e) => { toast(explain(e), { tone: 'error' }); refreshStaged(slug); });
}

export const previewNow = (slug) => dev('preview', { slug }).catch((e) => toast(explain(e), { tone: 'error' }));

export async function discardNow(slug) {
  try { await dev('discard', { slug }); } catch (e) { toast(explain(e), { tone: 'error' }); }
  await refreshStaged(slug);
}
