// The transcript, painted by message index so a streamed reply only touches its own node. It follows the end of the
// chat until the user scrolls up; the jump button brings them back. Markdown is rendered without raw HTML.
import { renderMarkdown } from './markdown.js?v=23';
import { state, current, emit } from './state.js?v=23';
import { confirm } from '/_barebone/v1/app.js';
import { run, noteUndone } from './run.js?v=23';
import { undoable, undoNow } from './develop.js?v=23';
import { copy } from './clip.js?v=23';

const D = document;
const transcript = D.getElementById('transcript');
const feed = D.getElementById('feed');
const jump = D.getElementById('jump');
let shown = null;
let nodes = new Map();
let follow = true;
const opened = new Map();
// While a reply streams, its markdown is redrawn at most this often (a full redraw on every token is quadratic over a long answer).
// The final text is always drawn once the reply completes, because the streaming flag turns off then.
const STREAM_MS = 250;
let streamTimer = 0;

function el(tag, cls, text) {
  const e = D.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined) e.textContent = text;
  return e;
}
const icon = (name) => { const i = D.createElement('bb-icon'); i.setAttribute('name', name); i.setAttribute('aria-hidden', 'true'); return i; };
const pin = () => { transcript.scrollTop = transcript.scrollHeight; };
const atEnd = () => transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight < 48;

function fold(key, label, open) {
  const d = el('details', 'ag-fold');
  d.open = opened.has(key) ? opened.get(key) : open;
  d.addEventListener('toggle', () => opened.set(key, d.open));
  const s = el('summary', 'bb-subhead ag-sum');
  s.append(icon('chevron-right'), label);
  d.append(s);
  return d;
}

function userNode(m) {
  const n = el('div', 'ag-msg ag-user');
  if (m._atts?.length) {
    const box = el('div', 'ag-att');
    for (const a of m._atts) {
      if (a.thumb) { const img = D.createElement('img'); img.className = 'ag-thumb'; img.alt = a.name; img.src = a.thumb; box.append(img); }
      else { const c = el('span', 'ag-chip'); c.append(icon('file-text'), el('span', 'bb-footnote ag-chip-name', a.name)); box.append(c); }
    }
    n.append(box);
  }
  if (m._text) n.append(el('p', 'bb-body ag-wrap', m._text));
  return n;
}

function assistantNode(m, live) {
  const n = el('div', 'ag-msg ag-assistant');
  if (m._reasoning) {
    const d = fold(`r${m._i}`, el('span', 'ag-sum-text', live && !m.content ? 'Thinking…' : 'Thought'), false);
    d.append(el('p', 'bb-footnote ag-wrap ag-think-text', m._reasoning));
    n.append(d);
  }
  if (m.content) n.append(renderMarkdown(m.content, copy));
  if (m.content && !live) {
    const b = el('button', 'bb-btn bb-btn-ghost bb-btn-sm ag-copy');
    b.type = 'button';
    b.setAttribute('aria-label', 'Copy reply');
    b.append(icon('copy'));
    b.addEventListener('click', () => copy(m.content));
    n.append(b);
  }
  if (m._applied && !live) n.append(appliedRow(m._applied));
  return n;
}

/** "2 files updated · Undo" under the reply whose changes went live. Undo goes away once undo.js forgot them. */
function appliedRow({ id, changes }) {
  const slug = state.ws;
  const row = el('div', 'ag-applied');
  row.append(el('span', 'bb-footnote', `${changes} file${changes === 1 ? '' : 's'} updated`));
  const later = undoable(slug).indexOf(id);
  if (later < 0 || run.busy) return row;
  const b = el('button', 'bb-btn bb-btn-ghost bb-btn-sm', 'Undo');
  b.type = 'button';
  b.addEventListener('click', async () => {
    if (later && !(await confirm(`Undo this and ${later} later change${later === 1 ? '' : 's'} to ${slug}?`, { destructive: true, ok: 'Undo' }))) return;
    const chat = current();
    if (!run.busy && (await undoNow(slug, id)) && chat) noteUndone(chat);
  });
  row.append(b);
  return row;
}

const stepLine = (m) => {
  const a = m._args || {};
  const target = a.path || a.url || a.from || a.title || a.pattern || '';
  return `${m._name}${target ? ` ${target}` : ''}${m._status === 'denied' ? ' (declined)' : m._status === 'error' ? ' (failed)' : ''}`;
};

function stepsNode(group, live) {
  const label = group.length > 1 ? `${stepLine(group.at(-1))} · ${group.length} steps` : stepLine(group[0]);
  const d = fold(`s${group[0]._i}`, el('span', 'ag-sum-text', label), false);
  const ul = el('ul', 'ag-step-list');
  for (const m of group) {
    const li = el('li', 'bb-footnote ag-wrap', stepLine(m));
    const pre = el('p', 'bb-footnote ag-wrap ag-step-out', m.content.slice(0, 500));
    li.append(pre);
    ul.append(li);
  }
  d.append(ul);
  if (live) d.classList.add('ag-live');
  return d;
}

function items(chat) {
  const out = [];
  let group = null;
  chat.messages.forEach((m, i) => {
    m._i = i;
    if (m.role === 'tool') {
      if (!group) { group = []; out.push({ key: `s${i}`, kind: 'steps', group }); }
      group.push(m);
      return;
    }
    group = null;
    if (m._nudge) return; // the harness's own prompts to the model are not part of the visible chat
    if (m._summary) {
      out.push({ key: `u${i}`, kind: 'user', m: { _text: 'Earlier messages were summarised to save space.' }, sig: 'sum' });
      return;
    }
    if (m.role === 'user') out.push({ key: `u${i}`, kind: 'user', m, sig: m._text });
    else out.push({ key: `a${i}`, kind: 'assistant', m });
  });
  return out;
}

const empty = () => {
  const app = state.ws !== 'home';
  const n = el('div', 'bb-empty ag-empty');
  n.append(icon('sparkles'), el('h2', 'bb-title3', app ? `What should ${state.ws} do?` : 'What should we work on?'), el('p', 'bb-subhead', app ? 'Describe the app or the change. It goes live when the agent is done, and you can undo it.' : 'Ask about the documents and files you have shared with this app. Changes always wait for your approval.'));
  return n;
};

export function sync() {
  const chat = current();
  if (!chat) return;
  if (chat.id !== shown) { shown = chat.id; feed.replaceChildren(); nodes = new Map(); follow = true; }
  const busy = run.chatId === chat.id && run.busy;
  const view = items(chat).map((it, idx, all) => {
    const live = busy && idx === all.length - 1;
    if (it.kind === 'user') return { key: it.key, sig: `${it.sig}${it.m._atts?.length || 0}`, make: () => userNode(it.m) };
    if (it.kind === 'steps') return { key: it.key, sig: `${it.group.length}${it.group.map((g) => g._status).join()}${live}`, make: () => stepsNode(it.group, live) };
    return { key: it.key, sig: `${it.m.content}|${it.m._reasoning}|${live}${it.m._applied ? `|${undoable(state.ws).indexOf(it.m._applied.id)}${run.busy}` : ''}`, make: () => assistantNode(it.m, live), streaming: live };
  });
  if (!view.length) view.push({ key: 'empty', sig: `e${state.ws}`, make: empty });
  if (busy && !run.cards.length) view.push({ key: 'working', sig: 'w', make: () => { const w = el('div', 'ag-working'); w.append(el('span', 'bb-skeleton ag-busy'), el('span', 'bb-caption', 'Working…')); return w; } });
  const keep = new Set(view.map((v) => v.key));
  for (const [k, v] of nodes) if (!keep.has(k)) { v.node.remove(); nodes.delete(k); }
  let prev = null;
  for (const v of view) {
    let rec = nodes.get(v.key);
    if (rec && v.streaming && rec.sig !== v.sig && Date.now() - rec.at < STREAM_MS) {
      // Too soon to redraw the streaming reply: keep the old node and let a timer draw the newest text.
      if (!streamTimer) streamTimer = setTimeout(() => { streamTimer = 0; emit(); }, STREAM_MS - (Date.now() - rec.at));
      prev = rec.node;
      continue;
    }
    if (!rec || rec.sig !== v.sig) {
      const node = v.make();
      if (rec) rec.node.replaceWith(node); else feed.insertBefore(node, prev ? prev.nextSibling : feed.firstChild);
      rec = { node, sig: v.sig, at: Date.now() };
      nodes.set(v.key, rec);
    }
    prev = rec.node;
  }
  if (follow) pin();
  jump.hidden = follow || transcript.scrollHeight <= transcript.clientHeight + 8;
}

export function init() {
  transcript.addEventListener('scroll', () => { follow = atEnd(); jump.hidden = follow; }, { passive: true });
  // The keyboard makes the transcript shorter: the newest message stays in view.
  new ResizeObserver(() => { if (follow) pin(); }).observe(transcript);
  jump.addEventListener('click', () => { follow = true; pin(); jump.hidden = true; });
}
export const followNow = () => { follow = true; };
export const hasChats = () => state.chats.length > 0;
