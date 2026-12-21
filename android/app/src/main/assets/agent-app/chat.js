// The transcript. Painted incrementally by line id so a streamed reply only touches its own node, never the whole list,
// and so streaming text does not animate. Following: the list stays pinned to its end until the user scrolls up;
// a jump button brings them back.
import { renderMarkdown } from './markdown.js';
import * as store from './store.js';
import { run, copyText } from './ui.js';

const D = document;
const transcript = D.getElementById('transcript');
const feed = D.getElementById('feed');
const jump = D.getElementById('jump');

const STATE_LABEL = { working: 'working', needs_apply: 'needs apply', suggestion: 'suggestion' };

let shownTab = null;
let nodes = new Map(); // key -> { node, sig }
let follow = true;
let lastHeight = 0;
/** User choices for the collapsibles, by item key: they win over the default. */
const opened = new Map();

function el(tag, cls, text) {
  const e = D.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined && text !== null) e.textContent = text;
  return e;
}
function iconEl(name) {
  const i = D.createElement('bb-icon');
  i.setAttribute('name', name);
  i.setAttribute('aria-hidden', 'true');
  return i;
}

const atBottom = () => transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight < 48;
function pin() { transcript.scrollTop = transcript.scrollHeight; }
function updateJump() {
  const overflow = transcript.scrollHeight > transcript.clientHeight + 8;
  jump.hidden = follow || !overflow;
}

function attachments(list) {
  const wrap = el('div', 'ag-att');
  for (const a of list) {
    if (a.kind === 'image' && typeof a.thumb === 'string' && /^(\/thumb\/|data:image\/)/.test(a.thumb)) {
      const img = D.createElement('img');
      img.className = 'ag-thumb';
      img.alt = a.name || 'Image';
      img.src = a.thumb;
      wrap.append(img);
    } else {
      const chip = el('span', 'ag-chip');
      chip.append(iconEl(a.kind === 'pdf' ? 'file' : 'file-text'), el('span', 'bb-footnote ag-chip-name', a.name || 'File'));
      wrap.append(chip);
    }
  }
  return wrap;
}

function userNode(line) {
  const n = el('div', 'ag-msg ag-user');
  if (line.attachments?.length) n.append(attachments(line.attachments));
  if (line.text.trim()) n.append(el('p', 'bb-body ag-wrap', line.text));
  return n;
}

function assistantNode(line, streaming) {
  const n = el('div', 'ag-msg ag-assistant');
  n.append(renderMarkdown(line.text, copyText));
  if (!streaming) {
    const b = el('button', 'bb-btn bb-btn-ghost bb-btn-sm ag-copy');
    b.type = 'button';
    b.setAttribute('aria-label', 'Copy reply');
    b.append(iconEl('copy'));
    b.addEventListener('click', () => copyText(line.text));
    n.append(b);
  }
  return n;
}

function collapsible(key, summary, defaultOpen) {
  const d = el('details', 'ag-fold');
  d.open = opened.has(key) ? opened.get(key) : defaultOpen;
  d.addEventListener('toggle', () => { opened.set(key, d.open); });
  const s = el('summary', 'bb-subhead ag-sum');
  s.append(iconEl('chevron-right'), summary);
  d.append(s);
  return d;
}

/** "Thinking…" and "Compacting…" are the host's in-progress markers, not reasoning text. */
const isMarker = (t) => /^(Thinking|Compacting)…?$/.test(t.trim());

function markerNode(text) {
  const w = el('div', 'ag-working');
  w.append(el('span', 'bb-skeleton ag-busy'), el('span', 'bb-caption', text.trim()));
  return w;
}

function reasoningNode(item, live) {
  const d = collapsible(item.key, el('span', 'ag-sum-text', 'Thinking…'), live);
  d.classList.add('ag-think');
  d.append(el('p', 'bb-footnote ag-wrap ag-think-text', item.line.text));
  return d;
}

function stepsNode(item, live) {
  const last = item.lines[item.lines.length - 1].text.trim();
  const count = item.lines.length;
  const label = el('span', 'ag-sum-text', count > 1 ? `${last} · ${count} steps` : last);
  const d = collapsible(item.key, label, false);
  d.classList.add('ag-steps');
  if (live) d.classList.add('ag-live');
  const ul = el('ul', 'ag-step-list');
  for (const l of item.lines) ul.append(el('li', 'bb-footnote ag-wrap', l.text));
  d.append(ul);
  return d;
}

function othersNode(others) {
  const box = el('div', 'ag-others');
  for (const t of others) {
    const b = el('button', 'ag-other');
    b.type = 'button';
    b.dataset.tab = t.id;
    const parts = [t.title, STATE_LABEL[t.state] || 'idle'];
    if (t.snippet) parts.push(t.snippet);
    b.append(el('span', 'bb-caption bb-truncate', parts.join(' · ')));
    b.addEventListener('click', () => run('select', { id: t.id }));
    box.append(b);
  }
  return box;
}

function emptyNode(home, title) {
  const n = el('div', 'bb-empty ag-empty');
  n.append(iconEl('sparkles'));
  n.append(el('h2', 'bb-title3', home ? 'What should we build?' : `Work on ${title}`));
  n.append(el('p', 'bb-subhead', home ? 'Ask for an app, a change to one, or a question about your phone.' : 'Describe a change. The agent edits this app, you review it, then preview it.'));
  return n;
}

function itemsOf(tab) {
  const out = [];
  let steps = null;
  for (const l of tab.lines) {
    if (l.role === 'tool') {
      if (l.blank) continue;
      if (!steps) { steps = { key: `steps:${l.id}`, kind: 'steps', lines: [] }; out.push(steps); }
      steps.lines.push(l);
      continue;
    }
    steps = null;
    if (l.blank) continue;
    out.push({ key: l.id, kind: l.role, line: l });
  }
  return out;
}

// A line's `rev` (set by the store when it arrives) changes exactly when the line does, so it is the whole signature:
// no per-tick string building from the text, and a streamed reply re-renders only its own node.

/** Paints the transcript of `tab`. */
export function sync(tab, snap) {
  if (tab.id !== shownTab) {
    shownTab = tab.id;
    feed.replaceChildren();
    nodes = new Map();
    follow = true;
  }
  const items = itemsOf(tab);
  const view = [];
  const home = store.isHome(tab);
  if (home) {
    const others = snap.tabs.filter((t) => !t.empty && !store.isHome(t));
    if (others.length) view.push({ key: 'others', sig: others.map((t) => `${t.id}${t.title}${t.state}${t.snippet}`).join('\n'), make: () => othersNode(others) });
  }
  items.forEach((it, idx) => {
    const lastItem = idx === items.length - 1;
    const live = tab.busy && lastItem;
    if (it.kind === 'user') view.push({ key: it.key, sig: it.line.rev, make: () => userNode(it.line) });
    else if (it.kind === 'assistant') view.push({ key: it.key, sig: `${it.line.rev}${live}`, make: () => assistantNode(it.line, live) });
    else if (it.kind === 'reasoning' && isMarker(it.line.text)) view.push({ key: it.key, sig: it.line.rev, make: () => markerNode(it.line.text) });
    else if (it.kind === 'reasoning') view.push({ key: it.key, sig: `${it.line.rev}${live}`, make: () => reasoningNode(it, live) });
    else if (it.kind === 'steps') view.push({ key: it.key, sig: `${it.lines.map((l) => l.rev).join(',')}${live}`, make: () => stepsNode(it, live) });
    else view.push({ key: it.key, sig: it.line.rev, make: () => assistantNode(it.line, false) });
  });
  if (!items.length && !tab.busy) view.push({ key: 'empty', sig: `${home}${tab.title}`, make: () => emptyNode(home, tab.title) });
  const last = items[items.length - 1];
  const marked = last && last.kind === 'reasoning' && isMarker(last.line.text);
  if (tab.busy && !marked) view.push({ key: 'working', sig: 'w', make: () => { const w = el('div', 'ag-working'); w.append(el('span', 'bb-skeleton ag-busy'), el('span', 'bb-caption', 'Working…')); return w; } });

  const keep = new Set(view.map((v) => v.key));
  for (const [k, v] of nodes) if (!keep.has(k)) { v.node.remove(); nodes.delete(k); }
  let prev = null;
  for (const v of view) {
    let rec = nodes.get(v.key);
    if (!rec) {
      rec = { node: v.make(), sig: v.sig };
      nodes.set(v.key, rec);
    } else if (rec.sig !== v.sig) {
      const fresh = v.make();
      rec.node.replaceWith(fresh);
      rec = { node: fresh, sig: v.sig };
      nodes.set(v.key, rec);
    }
    const want = prev ? prev.nextSibling : feed.firstChild;
    if (rec.node !== want) feed.insertBefore(rec.node, want);
    prev = rec.node;
  }
  if (follow) pin();
  updateJump();
}

/** The user sent something: follow the reply. */
export function followNow() { follow = true; pin(); updateJump(); }

export function init() {
  transcript.addEventListener('scroll', () => {
    follow = atBottom();
    updateJump();
  }, { passive: true });
  jump.addEventListener('click', () => { follow = true; pin(); updateJump(); });
  new ResizeObserver(() => { if (follow) pin(); updateJump(); }).observe(feed);
  lastHeight = transcript.clientHeight;
  new ResizeObserver(() => {
    const h = transcript.clientHeight;
    // The keyboard opening shrinks the list: keep what was at the bottom visible instead of sliding under the input.
    if (follow) pin();
    else if (lastHeight > 0 && h < lastHeight) transcript.scrollTop += lastHeight - h;
    lastHeight = h;
    updateJump();
  }).observe(transcript);
  feed.addEventListener('click', (e) => {
    const a = e.target.closest?.('a.ag-link');
    if (!a) return;
    e.preventDefault();
    run('open.url', { url: a.dataset.url });
  });
}
