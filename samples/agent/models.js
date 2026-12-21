// The models the agent offers: the same list as the launcher's own agent (AgentModelChoices.kt), plus whether a model takes images.
import { getKv, setKv } from './db.js?v=19';
export const FREE_MODEL = 'nvidia/nemotron-3.5-super-vl:free';
export const DEFAULT_MODEL = 'z-ai/glm-5.3-flash';
/** The defaults that seed Recent. */
export const MODELS = [
  { id: FREE_MODEL, label: 'Nemotron 3.5 Super VL', free: true, vision: true },
  { id: 'z-ai/glm-5.3', label: 'GLM 5.3', free: false, vision: false },
  { id: DEFAULT_MODEL, label: 'GLM 5.3 Flash', free: false, vision: false },
];
/** OpenRouter's reasoning.effort values, lowest first. */
export const EFFORTS = ['minimal', 'low', 'medium', 'high'];
export const DEFAULT_EFFORT = 'minimal';
/** Context window used for the "context %" figure when the model does not say. */
export const CONTEXT_TOKENS = 128000;
export const FREE_NOTE = 'Free model: your prompts may be used for training.';

// Any OpenRouter model can be chosen, so metadata lives in a registry: the three defaults, every model the user picked
// (persisted with the Recent list so labels, vision and context length work offline), and the catalog once it is fetched.
const registry = new Map(MODELS.map((m) => [m.id, m]));
const RECENT_MAX = 8;
export const recent = MODELS.map((m) => m.id);

/** The part of an id after the slash, the label of a model nothing else is known about. */
const tail = (id) => String(id).split('/').pop();
export const find = (id) => registry.get(id) || { id, label: tail(id), free: String(id).endsWith(':free'), vision: false };
export const labelOf = (id) => find(id).label;
export const hasVision = (id) => !!find(id).vision;
/** The model's context length in tokens, or the CONTEXT_TOKENS fallback. */
export const contextWindow = (id) => find(id).contextLength || CONTEXT_TOKENS;
export const isKnownWindow = (id) => !!find(id).contextLength;

export async function loadRecent() {
  try {
    const saved = await getKv('recent-models');
    if (!Array.isArray(saved) || !saved.length) return;
    for (const m of saved) if (m?.id) registry.set(m.id, { ...registry.get(m.id), ...m });
    recent.splice(0, recent.length, ...saved.filter((m) => m?.id).map((m) => m.id));
  } catch (e) { /* no stored list: the defaults stay */ }
}

/** Puts a model first in Recent and remembers its metadata. */
export function remember(meta) {
  registry.set(meta.id, { ...registry.get(meta.id), ...meta });
  recent.splice(0, recent.length, meta.id, ...recent.filter((id) => id !== meta.id).slice(0, RECENT_MAX - 1));
  setKv('recent-models', recent.map((id) => find(id))).catch(() => undefined);
}

// The catalog (public, no key): once per session in memory, and a day in storage so the sheet opens at once next time.
const CATALOG_URL = 'https://openrouter.ai/api/v1/models';
const CATALOG_TTL = 24 * 60 * 60 * 1000;
let catalog = null;

const perMillion = (s) => { const n = Number(s); return Number.isFinite(n) && n >= 0 ? Math.round(n * 1e8) / 100 : null; };
function slim(m) {
  const inPrice = perMillion(m.pricing?.prompt);
  const outPrice = perMillion(m.pricing?.completion);
  return {
    id: m.id, label: m.name || tail(m.id), free: inPrice === 0 && outPrice === 0, vision: !!m.architecture?.input_modalities?.includes('image'),
    contextLength: Number(m.context_length) || 0, inPrice, outPrice,
  };
}

/** Resolves the model list ({id, label, free, vision, contextLength, inPrice, outPrice}); throws when there is neither cache nor network. */
export async function loadCatalog() {
  if (catalog) return catalog;
  let cached = null;
  try { cached = await getKv('model-catalog'); } catch (e) { /* none */ }
  if (cached?.models?.length && Date.now() - cached.t < CATALOG_TTL) return (catalog = cached.models);
  try {
    const res = await fetch(CATALOG_URL);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const models = ((await res.json()).data || []).filter((m) => m?.id).map(slim);
    if (!models.length) throw new Error('empty list');
    catalog = models;
    setKv('model-catalog', { t: Date.now(), models }).catch(() => undefined);
    return catalog;
  } catch (e) {
    if (cached?.models?.length) return (catalog = cached.models);
    throw new Error('Could not load the model list from OpenRouter. Check the connection.');
  }
}

/** "$0.15", "$12", or "Free"; null prices (unknown or variable) read "Varies". */
export const priceText = (m) => (m.free ? 'Free' : m.inPrice === null || m.outPrice === null ? 'Varies' : `$${+m.inPrice.toFixed(2)} in · $${+m.outPrice.toFixed(2)} out per M`);
