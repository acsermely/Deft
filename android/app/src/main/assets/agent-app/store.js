// The page's copy of the host's state. The host pushes a full `state` snapshot on first load and on a resync, then small
// events: `meta` (everything but tab content and dictation), `voice` (dictation), `tab` (a whole tab the page does not
// have yet) and `lines` (what changed in one tab: changed lines, removed ids, an order only when a line moved).
// Views read it through the helpers here and are told to repaint through onChange.
const subs = new Set();
const gapSubs = new Set();
let snap = null;

/** Lines get a revision when they arrive: an unchanged line keeps its object and revision, so views can cache by it. */
let revCounter = 0;
function lineOf(l) {
  return { ...l, rev: ++revCounter, blank: !String(l.text || '').trim() && !(l.attachments && l.attachments.length) };
}

const EFFORTS = ['minimal', 'low', 'medium', 'high'];

function tabOf(t) {
  return {
    id: t.id,
    workspaceId: t.workspaceId ?? t.id,
    title: t.title || '',
    empty: !!t.empty,
    busy: !!t.busy,
    pending: !!t.pending,
    hasProposal: !!t.hasProposal,
    snippet: t.snippet || '',
    state: t.state || 'idle',
    error: t.error || null,
    sessionId: t.sessionId ?? null,
    sessionTitle: t.sessionTitle || '',
    sessionBlank: t.sessionBlank !== false,
    unread: !!t.unread,
    unreadOther: !!t.unreadOther,
    contextTokens: t.contextTokens || 0,
    contextPercent: t.contextPercent,
    sessions: t.sessions || [],
    seq: t.seq || 0,
    lines: (t.lines || []).map(lineOf),
    pendingTools: t.pendingTools || [],
    staged: t.staged || [],
  };
}

function snapOf(d) {
  const a = d.agent || {};
  return {
    selectedId: d.selectedId,
    tabs: (d.tabs || []).map(tabOf),
    drafts: d.drafts || {},
    refused: d.refused || null,
    signedIn: d.signedIn !== false,
    agent: {
      model: a.model || '',
      modelLabel: a.modelLabel || '',
      models: a.models || [],
      effort: a.effort || 'medium',
      efforts: a.efforts || EFFORTS,
      fast: !!a.fast,
      contextWindow: a.contextWindow || 1,
      freeNote: a.freeNote || '',
      compactFromPercent: a.compactFromPercent ?? 50,
    },
    listening: !!d.listening,
    partial: d.partial || '',
    dictationError: d.dictationError || null,
    previewOpen: !!d.previewOpen,
    previewSlug: d.previewSlug || null,
    notificationsAllowed: d.notificationsAllowed !== false,
    workspaces: {
      recent: d.workspaces?.recent || [],
      all: d.workspaces?.all || [],
      shared: { available: !!d.workspaces?.shared?.available, folders: d.workspaces?.shared?.folders || [] },
    },
    maxAttachments: d.maxAttachments || 4,
    focusTick: 0,
  };
}

const META_KEYS = ['selectedId', 'drafts', 'refused', 'signedIn', 'previewOpen', 'previewSlug', 'notificationsAllowed'];

/** One `lines` event on a tab: drop, replace in place or append, then reorder if asked. */
function applyLines(d) {
  const i = snap.tabs.findIndex((x) => x.id === d.tabId);
  const cur = snap.tabs[i];
  if (!cur || d.seq > cur.seq + 1) { for (const fn of gapSubs) fn(); return false; }
  if (d.seq <= cur.seq) return false; // overtaken by a snapshot
  const gone = new Set(d.remove || []);
  let lines = gone.size ? cur.lines.filter((l) => !gone.has(l.id)) : cur.lines.slice();
  const at = new Map(lines.map((l, k) => [l.id, k]));
  for (const raw of d.upsert || []) {
    const l = lineOf(raw);
    if (at.has(l.id)) lines[at.get(l.id)] = l;
    else { at.set(l.id, lines.length); lines.push(l); }
  }
  if (d.order) {
    const by = new Map(lines.map((l) => [l.id, l]));
    lines = d.order.map((id) => by.get(id)).filter(Boolean);
  }
  const next = d.tab ? tabOf({ ...d.tab, lines: [] }) : { ...cur };
  next.lines = lines;
  next.seq = d.seq;
  snap.tabs[i] = next;
  return true;
}

/** Applies a pushed event. Returns true when the state changed. */
export function apply(msg) {
  if (msg.event === 'state') {
    const tick = snap ? snap.focusTick : 0;
    snap = snapOf(msg.data || {});
    snap.focusTick = tick;
  } else if (msg.event === 'focus' && snap) {
    snap.focusTick += 1;
  } else if (msg.event === 'tab' && snap) {
    const t = tabOf(msg.data || {});
    const i = snap.tabs.findIndex((x) => x.id === t.id);
    if (i < 0) snap.tabs.push(t);
    else if (t.seq > snap.tabs[i].seq) snap.tabs[i] = t;
    else return false;
  } else if (msg.event === 'lines' && snap) {
    if (!applyLines(msg.data || {})) return false;
  } else if (msg.event === 'meta' && snap) {
    const d = msg.data || {};
    const next = snapOf({ ...d, tabs: [] });
    for (const k of META_KEYS) snap[k] = next[k];
    snap.agent = next.agent;
    snap.workspaces = next.workspaces;
    const by = new Map(snap.tabs.map((t) => [t.id, t]));
    const ids = d.tabIds || [];
    snap.tabs = ids.map((id) => by.get(id)).filter(Boolean);
    // A tab named but not held (its `tab` event was lost): ask for a snapshot.
    if (snap.tabs.length !== ids.length) for (const fn of gapSubs) fn();
  } else if (msg.event === 'voice' && snap) {
    const d = msg.data || {};
    snap.listening = !!d.listening;
    snap.partial = d.partial || '';
    snap.dictationError = d.dictationError || null;
  } else {
    return false;
  }
  for (const fn of subs) fn();
  return true;
}

export const onChange = (fn) => { subs.add(fn); return () => subs.delete(fn); };
/** Called when an event shows the page missed one (a `lines` sequence gap, a tab it was never sent): ask for a snapshot. */
export const onGap = (fn) => { gapSubs.add(fn); return () => gapSubs.delete(fn); };
export const get = () => snap;
export const currentTab = () => snap && (snap.tabs.find((t) => t.id === snap.selectedId) || snap.tabs[0] || null);
export const isHome = (t) => !!t && (t.workspaceId === 'home' || t.workspaceId === 'home-canvas');
/** The workspace slug of a tab that holds an app; null for Home and the empty tab. */
export const slugOf = (t) => (t && !t.empty && !isHome(t) ? t.workspaceId : null);
