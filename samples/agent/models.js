// The models the agent offers. Everything about a model comes from OpenRouter's public list; only the suggested ids are fixed.
import { getKv, setKv } from './db.js?v=37';
export const FREE_MODEL = 'openrouter/free';
export const DEFAULT_MODEL = '~deepseek/deepseek-flash-latest';
/** OpenRouter's reasoning efforts, lowest first; and the ones offered when a model does not list its own. */
const RANK = ['none', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'];
export const EFFORTS = ['minimal', 'low', 'medium', 'high'];
export const DEFAULT_EFFORT = 'medium';
/**
 * The suggested models. "~…-latest" ids always point at the newest version, so a new release needs no deploy. The
 * details are only a start for a first run with no network: the live list replaces them (refreshModels).
 */
export const MODELS = [
  { id: DEFAULT_MODEL, label: 'DeepSeek Flash Latest', free: false, vision: true, contextLength: 1048576, efforts: ['none', 'low', 'high', 'max'] },
  { id: '~anthropic/claude-opus-latest', label: 'Claude Opus Latest', free: false, vision: true, contextLength: 1000000, efforts: ['low', 'medium', 'high', 'xhigh', 'max'] },
  // Not one model: OpenRouter picks a free one for every request.
  { id: FREE_MODEL, label: 'Free Models Router', free: true, vision: true, contextLength: 200000, efforts: [] },
];
/** Context window used for the "context %" figure when the model does not say. */
export const CONTEXT_TOKENS = 128000;
export const FREE_NOTE = 'Free model: your prompts may be used for training.';

// Any OpenRouter model can be chosen, so metadata lives in a registry: the suggested models, every model the user picked
// (persisted with the Recent list so labels, vision and context length work offline), and the whole list once it is known.
const registry = new Map(MODELS.map((m) => [m.id, m]));
const RECENT_MAX = 8;
/** Models the user picked from the full list, newest first. The suggested ones are always shown, so they are not in it. */
export const recent = [];
export const isSuggested = (id) => MODELS.some((m) => m.id === id);

/** The part of an id after the slash, the label of a model nothing else is known about. */
const tail = (id) => String(id).split('/').pop();
export const find = (id) => registry.get(id) || { id, label: tail(id), free: String(id).endsWith(':free'), vision: false };
export const labelOf = (id) => find(id).label;
export const hasVision = (id) => !!find(id).vision;
/** The most the model takes, in tokens, or the CONTEXT_TOKENS fallback. */
export const maxContext = (id) => find(id).contextLength || CONTEXT_TOKENS;

// How much of a model's context a chat may fill before it is compacted: a percentage the user sets per model.
export const CONTEXT_STEPS = [0, 25, 50, 75, 100];
const CONTEXT_SHARE = 50;
// The prompt, the tools and the room kept for a reply need this much; with less, every message would compact the chat.
const MIN_CONTEXT = 64000;
const shares = {};
/** The smallest step that leaves enough room to work in; a small model gets all it has. */
export const minShare = (id) => CONTEXT_STEPS.find((s) => (maxContext(id) * s) / 100 >= MIN_CONTEXT) || 100;
export const contextShare = (id) => Math.max(minShare(id), shares[id] ?? CONTEXT_SHARE);
/** The context the Agent uses with a model, in tokens: its share of the maximum. */
export const contextWindow = (id) => Math.round((maxContext(id) * contextShare(id)) / 100);

export function setContextShare(id, percent) {
  const step = CONTEXT_STEPS.reduce((best, s) => (Math.abs(s - percent) < Math.abs(best - percent) ? s : best));
  shares[id] = Math.max(minShare(id), step);
  setKv('context-shares', shares).catch(() => undefined);
}

export async function loadShares() {
  try { Object.assign(shares, await getKv('context-shares')); } catch (e) { /* none stored: the default share */ }
}
export const isKnownWindow = (id) => !!find(id).contextLength;
/** The reasoning efforts a model takes, lowest first; empty when it does not reason. */
export const effortsOf = (id) => find(id).efforts || EFFORTS;

/** The effort to send: the wanted one, else the closest the model takes (the lower of two; "none" only when wanted). */
export function effortFor(id, wanted) {
  const all = effortsOf(id);
  if (!all.length || all.includes(wanted)) return all.length ? wanted : undefined;
  const at = RANK.indexOf(wanted);
  const some = all.filter((e) => e !== 'none');
  return some.reduce((best, e) => (Math.abs(RANK.indexOf(e) - at) < Math.abs(RANK.indexOf(best) - at) ? e : best), some[0]);
}

/** The lowest reasoning effort the model takes, but not "none"; undefined when it takes none. */
export const lowestEffort = (id) => effortsOf(id).find((e) => e !== 'none');

export async function loadRecent() {
  try {
    const saved = await getKv('recent-models');
    if (!Array.isArray(saved) || !saved.length) return;
    for (const m of saved) if (m?.id) registry.set(m.id, { ...registry.get(m.id), ...m });
    recent.splice(0, recent.length, ...saved.filter((m) => m?.id && !isSuggested(m.id)).map((m) => m.id));
  } catch (e) { /* no stored list */ }
}

const saveRecent = () => setKv('recent-models', recent.map((id) => find(id))).catch(() => undefined);

/** Takes a model off the user's picks. A chat that uses it goes on with it. */
export function forgetPick(id) {
  const at = recent.indexOf(id);
  if (at < 0) return;
  recent.splice(at, 1);
  saveRecent();
}

/** Puts a model first in Recent and remembers its metadata. */
export function remember(meta) {
  registry.set(meta.id, { ...registry.get(meta.id), ...meta });
  if (isSuggested(meta.id)) return;
  recent.splice(0, recent.length, meta.id, ...recent.filter((id) => id !== meta.id).slice(0, RECENT_MAX - 1));
  saveRecent();
}

// The catalog (public, no key), kept in storage. It is read when the Agent opens and fetched again once it is a day old.
const CATALOG_URL = 'https://openrouter.ai/api/v1/models';
const CATALOG_TTL = 24 * 60 * 60 * 1000;
const CATALOG_TIMEOUT = 20 * 1000;
const CATALOG_SHAPE = 3; // raise it when slim() keeps other fields, so a stored list in the old shape is fetched again
let catalog = null;
let fetchedAt = 0;
let fetching = null;

const perMillion = (s) => { const n = Number(s); return Number.isFinite(n) && n >= 0 ? Math.round(n * 1e8) / 100 : null; };

/** null: it reasons but does not say at which efforts. */
function effortList(r) {
  if (!r) return [];
  return r.supported_efforts?.length ? RANK.filter((e) => r.supported_efforts.includes(e)) : null;
}

export function slim(m) {
  const inPrice = perMillion(m.pricing?.prompt);
  const outPrice = perMillion(m.pricing?.completion);
  return {
    id: m.id, label: m.name?.replace(/^[^:]+: /, '') || tail(m.id), free: inPrice === 0 && outPrice === 0, vision: !!m.architecture?.input_modalities?.includes('image'),
    contextLength: Number(m.context_length) || 0, inPrice, outPrice, efforts: effortList(m.reasoning), expires: m.expiration_date || null,
    // A "~…-latest" id is an alias: its endpoints are those of aliasOf. maxOut is the catalog's one provider, not a limit.
    aliasOf: m.alias_target?.slug || '', maxOut: Number(m.top_provider?.max_completion_tokens) || 0,
    // The Agent works through tools and streamed chat; ":batch" models, for one, answer only on the batch endpoint.
    usable: !!m.supported_parameters?.includes('tools') && (!m.endpoints || m.endpoints.some((e) => String(e).includes('chat/completions'))),
  };
}

function setCatalog(models, t) {
  catalog = models;
  fetchedAt = t;
  for (const m of models) registry.set(m.id, m);
}

/** The stored list, when there is one. */
export async function loadStored() {
  try {
    const c = await getKv('model-catalog');
    if (c?.shape === CATALOG_SHAPE && c.models?.length) setCatalog(c.models, c.t);
  } catch (e) { /* none */ }
  try {
    for (const [id, v] of Object.entries((await getKv('reply-limits')) || {})) if (v?.value) limits.set(id, { value: v.value, t: v.t, retryAt: 0 });
  } catch (e) { /* none */ }
}

/** Fetches the list when it is missing or a day old. Throws when that fails; a list already known stays in use. */
export function refreshModels() {
  if (catalog && Date.now() - fetchedAt < CATALOG_TTL) return Promise.resolve();
  return (fetching ||= (async () => {
    try {
      const res = await fetch(CATALOG_URL, { signal: AbortSignal.timeout(CATALOG_TIMEOUT) });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const models = ((await res.json()).data || []).filter((m) => m?.id).map(slim);
      if (!models.length) throw new Error('empty list');
      setCatalog(models, Date.now());
      setKv('model-catalog', { shape: CATALOG_SHAPE, t: fetchedAt, models }).catch(() => undefined);
    } finally { fetching = null; }
  })());
}

/**
 * The models the Agent can use, for the picker. A known list is given at once, and an old one is refreshed behind it;
 * throws when there is neither a list nor network.
 */
export async function loadCatalog() {
  const fresh = refreshModels();
  if (catalog) fresh.catch(() => undefined);
  else {
    try { await fresh; } catch (e) { throw new Error('Could not load the model list from OpenRouter. Check the connection.'); }
  }
  return catalog.filter((m) => m.usable);
}

/** True when the list is known and the model is no longer in it. */
export const isGone = (id) => !!catalog && !catalog.some((m) => m.id === id);
/** The suggested model to offer in place of one that is gone: a free one for a free one. */
export const replacementFor = (id) => find(find(id).free ? FREE_MODEL : DEFAULT_MODEL);
/** "leaves OpenRouter Jan 10", or '' when no end is announced. */
export const expiryText = (m) => (m.expires ? `leaves OpenRouter ${new Date(`${m.expires.slice(0, 10)}T12:00`).toLocaleDateString([], { month: 'short', day: 'numeric' })}` : '');

/**
 * "from $0.15 in · …" (the list has one low price, and a dearer provider may answer) or "Free"; null prices (variable)
 * read "Varies", and "Paid" when the list was never loaded.
 */
export const priceText = (m) => (m.free ? 'Free' : m.inPrice === undefined ? 'Paid' : m.inPrice === null || m.outPrice === null ? 'Varies' : `from $${+m.inPrice.toFixed(2)} in · $${+m.outPrice.toFixed(2)} out per M`);

// The reply limit of a model: the highest max_completion_tokens that at least half of the providers taking tools allow.
// It comes from the endpoint list (the catalog's top_provider is one provider and far too low). Kept for a day in memory
// and in storage; a failed fetch keeps the last value and is not tried again for a few minutes.
export const LIMIT_FALLBACK = 32000;
/** How long a turn waits for a limit, and each fetch may take. Tests shorten it. */
export const limitBudget = { ms: 5000 };
const LIMIT_TTL = 24 * 60 * 60 * 1000;
const LIMIT_RETRY = 5 * 60 * 1000;
const limits = new Map(); // model id -> { value, t, retryAt }
const limitJobs = new Map(); // model id -> the fetch under way
let catalogRetry = 0;

/** `p`, or undefined once the time budget is spent (the fetch itself goes on and is kept when it lands). */
const within = (p) => {
  let timer;
  const timeout = new Promise((resolve) => { timer = setTimeout(() => resolve(undefined), limitBudget.ms); });
  return Promise.race([p, timeout]).finally(() => clearTimeout(timer));
};

/** The reply limit from a model's endpoints: the k-th largest of those that take tools, k being half of them, rounded up. */
export function limitFromEndpoints(endpoints) {
  const values = (endpoints || [])
    .filter((e) => e?.supported_parameters?.includes('tools'))
    .map((e) => Number(e.max_completion_tokens ?? e.context_length) || 0)
    .filter((v) => v > 0)
    .sort((a, b) => b - a);
  return values.length ? values[Math.ceil(values.length / 2) - 1] : 0;
}

/** Without endpoint data: the catalog's own limit for a model that is not an alias, else the fallback. */
const fallbackLimit = (m) => (!m.aliasOf && m.maxOut ? m.maxOut : LIMIT_FALLBACK);

const saveLimits = () => setKv('reply-limits', Object.fromEntries([...limits].filter(([, v]) => v.value).map(([id, v]) => [id, { value: v.value, t: v.t }]))).catch(() => undefined);

async function fetchReplyLimit(id) {
  const m = find(id);
  // An alias is asked by its target; a ":variant" by the model it varies.
  const slug = m.aliasOf || id.replace(/:[^/]+$/, '');
  try {
    const path = slug.split('/').map(encodeURIComponent).join('/');
    const res = await fetch(`https://openrouter.ai/api/v1/models/${path}/endpoints`, { signal: AbortSignal.timeout(limitBudget.ms) });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const value = limitFromEndpoints((await res.json())?.data?.endpoints) || fallbackLimit(m);
    limits.set(id, { value, t: Date.now(), retryAt: 0 });
    saveLimits();
    return value;
  } catch (e) {
    limits.set(id, { ...(limits.get(id) || {}), retryAt: Date.now() + LIMIT_RETRY });
    return null;
  } finally { limitJobs.delete(id); }
}

/**
 * The reply limit to ask for a model, in tokens. Never throws, and waits at most `limitBudget.ms` for the catalog and for
 * the endpoints; a turn that waits longer goes on with the last value, or the fallback.
 */
export async function replyLimit(id) {
  if (!catalog && Date.now() >= catalogRetry) {
    await within(refreshModels().catch(() => { catalogRetry = Date.now() + LIMIT_RETRY; }));
  }
  const m = find(id);
  // An alias whose target is not known yet: the fallback, and nothing stored, so the next turn asks again.
  if (id.startsWith('~') && !m.aliasOf) return fallbackLimit(m);
  const known = limits.get(id);
  if (known?.value && Date.now() - known.t < LIMIT_TTL) return known.value;
  if (known?.retryAt > Date.now()) return known?.value ?? fallbackLimit(m);
  if (!limitJobs.has(id)) limitJobs.set(id, fetchReplyLimit(id));
  const got = await within(limitJobs.get(id));
  return got ?? known?.value ?? fallbackLimit(m);
}
