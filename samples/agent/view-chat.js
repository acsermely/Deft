// The transcript, painted by message index so a streamed reply only touches its own node. It follows the end of the
// chat until the user scrolls up; the jump button brings them back. Markdown is rendered without raw HTML.
import { renderMarkdown } from './markdown.js?v=38';
import { state, current, emit, saveNow, setSettings } from './state.js?v=38';
import { find } from './models.js?v=38';
import { ideasFor } from './ideas.js?v=38';
import { confirm, toast } from '/_barebone/v1/app.js';
import { html, render } from '/_barebone/v1/dom.js';
import { call, supports } from '/_barebone/v1/bridge.js';
import { noteUndone, send } from './run.js?v=38';
import { runOf, busyIn } from './runs.js?v=38';
import { undoable, undoNow, openApp } from './develop.js?v=38';
import * as files from './file-undo.js?v=38';
import { mark } from './mark.js?v=38';
import { copy } from './clip.js?v=38';

const D = document;
const transcript = D.getElementById('transcript');
const feed = D.getElementById('feed');
const jump = D.getElementById('jump');
let shown = null;
let nodes = new Map();
let follow = true;
const opened = new Map();
const drawn = new WeakMap(); // reply node -> the message it shows
// While a reply streams, its markdown is redrawn at most this often (a full redraw on every token is quadratic over a long answer).
// The final text is always drawn once the reply completes, because the streaming flag turns off then.
const STREAM_MS = 250;
const THINK_MS = 60; // thinking is plain text that is only added to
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

/**
 * Draws the reply into `n`, its node from the last draw. The thinking fold stays the same element and only gets the new
 * words added: rebuilding it many times a second lost taps on it and got slower with every line. What is below is redrawn.
 */
function assistantNode(m, live, newest, n = el('div', 'ag-msg ag-assistant')) {
  let d = n.querySelector(':scope > .ag-fold');
  if (m._reasoning) {
    if (!d) {
      d = fold(`r${m._i}`, el('span', 'ag-sum-text'), false);
      d.append(el('p', 'bb-footnote ag-wrap ag-think-text', ''));
      d.lastChild.append('');
    }
    const label = live && !m.content ? 'Thinking…' : 'Thought';
    const name = d.querySelector('.ag-sum-text');
    if (name.textContent !== label) name.textContent = label;
    const words = d.lastChild.firstChild;
    // A reply that was dropped and asked again has a new message in the same place: its words are not a continuation.
    if (drawn.get(n) === m && m._reasoning.length >= words.length) words.appendData(m._reasoning.slice(words.length)); else words.data = m._reasoning;
  }
  drawn.set(n, m);
  if (!m._reasoning) n.replaceChildren(); else if (d.parentNode !== n) n.replaceChildren(d); else while (d.nextSibling) d.nextSibling.remove();
  if (m.content) n.append(renderMarkdown(m.content, copy));
  if (m.content && !live) {
    const b = el('button', 'bb-btn bb-btn-ghost bb-btn-sm ag-copy');
    b.type = 'button';
    b.setAttribute('aria-label', 'Copy reply');
    b.append(icon('copy'));
    b.addEventListener('click', () => copy(m.content));
    n.append(b);
  }
  if (m._applied && !live) n.append(appliedRow(m._applied, newest));
  return n;
}

/** "2 files updated · Open · Undo" under the reply whose changes went live. Open is there to try the newest update once: after that it would only lead away from the chat. An older launcher cannot open an app from here. Undo goes away once undo.js forgot them. */
function appliedRow(done, newest) {
  const { id, changes } = done;
  if (state.ws === 'home') return filesRow(id, changes);
  const slug = state.ws;
  const row = el('div', 'ag-applied');
  row.append(el('span', 'bb-footnote', `${changes} file${changes === 1 ? '' : 's'} updated`));
  if (newest && !done.opened && supports('develop.open')) {
    const open = el('button', 'bb-btn bb-btn-soft bb-btn-sm', 'Open');
    open.type = 'button';
    open.setAttribute('aria-label', `Open ${slug}`);
    open.addEventListener('click', async () => {
      const chat = current();
      if (!(await openApp(slug))) return;
      done.opened = true;
      if (chat) saveNow(chat);
      emit();
    });
    row.append(open);
  }
  const later = undoable(slug).indexOf(id);
  if (later < 0 || busyIn(slug)) return row;
  const b = el('button', 'bb-btn bb-btn-ghost bb-btn-sm', 'Undo');
  b.type = 'button';
  b.addEventListener('click', async () => {
    if (later && !(await confirm(`Undo this and ${later} later change${later === 1 ? '' : 's'} to ${slug}?`, { destructive: true, ok: 'Undo' }))) return;
    const chat = current();
    if (!busyIn(slug) && (await undoNow(slug, id)) && chat) noteUndone(chat);
  });
  row.append(b);
  return row;
}

/** "2 files changed · Undo" under a reply that changed the user's own files. */
function filesRow(id, changes) {
  const row = el('div', 'ag-applied');
  row.append(el('span', 'bb-footnote', `${changes} file${changes === 1 ? '' : 's'} changed`));
  if (!files.canUndo(id) || busyIn('home')) return row;
  const b = el('button', 'bb-btn bb-btn-ghost bb-btn-sm', 'Undo');
  b.type = 'button';
  b.addEventListener('click', async () => {
    const chat = current();
    if (busyIn('home') || b.disabled) return;
    b.disabled = true;
    try {
      await files.undo(call, id);
      toast('Undone');
      if (chat) noteUndone(chat, 'to their files, which are');
    } catch (e) { toast(e.message || 'Could not undo', { tone: 'error' }); }
    b.disabled = false;
    emit();
  });
  row.append(b);
  return row;
}

const stepLine = (m) => {
  const a = m._args || {};
  const target = a.path || a.url || a.from || a.title || a.name || a.pattern || '';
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
    // A screenshot from app_look: a small thumbnail, the picture itself is only what the model was sent.
    if (m._images?.length) { const img = D.createElement('img'); img.className = 'ag-thumb'; img.alt = 'Screenshot of the app'; img.src = m._images[0]; li.append(img); }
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

/** The user's first time here: they have not sent anything, and this page was not shown in an earlier visit. */
const firstTime = () => state.first && state.ws === 'home' && !state.chats.some((c) => c.messages.length);

const empty = () => {
  const ideas = firstTime() ? ideasFor(find(current().model).free) : [];
  if (ideas.length && !state.settings.welcomed) setSettings({ welcomed: true });
  const n = el('div', 'ag-empty');
  render(n, html`<div class="bb-empty">${mark('ag-mark-lg')}<h2 class="bb-title3">${state.ws === 'home' ? 'What do you want to build?' : `What should ${state.ws} do?`}</h2>
    ${ideas.length ? html`<div class="ag-ideas">${ideas.map(([label, request]) => html`<button class="bb-btn" type="button" @click=${() => send(request)}>${label}</button>`)}</div>` : null}</div>`);
  return n;
};

// Compared part by part: a finished reply is still the same string, so a long chat costs nothing here while a reply streams.
const same = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);

export function sync() {
  const chat = current();
  if (!chat) return;
  if (chat.id !== shown) { shown = chat.id; feed.replaceChildren(); nodes = new Map(); follow = true; }
  const run = runOf(chat);
  const busy = !!run;
  const newest = chat.messages.findLast((m) => m._applied);
  const view = items(chat).map((it, idx, all) => {
    const live = busy && idx === all.length - 1;
    if (it.kind === 'user') return { key: it.key, sig: [it.sig, it.m._atts?.length || 0], make: () => userNode(it.m) };
    if (it.kind === 'steps') return { key: it.key, sig: [live, ...it.group.map((g) => g._status), ...it.group.map((g) => !!g._images?.length)], make: () => stepsNode(it.group, live) };
    return { key: it.key, sig: [it.m.content, it.m._reasoning, live, ...(it.m._applied ? [files.canUndo(it.m._applied.id), undoable(state.ws).indexOf(it.m._applied.id), busyIn(state.ws), it.m === newest, it.m._applied.opened] : [])], make: (old) => assistantNode(it.m, live, it.m === newest, old), streaming: live, wait: it.m.content ? STREAM_MS : THINK_MS };
  });
  if (!view.length) view.push({ key: 'empty', sig: [state.ws, firstTime(), find(chat.model).free], make: empty });
  if (busy && !run.cards.length) view.push({ key: 'working', sig: [], make: () => { const w = el('div', 'ag-working'); w.append(el('span', 'bb-skeleton ag-busy'), el('span', 'bb-caption', 'Working…')); return w; } });
  const keep = new Set(view.map((v) => v.key));
  for (const [k, v] of nodes) if (!keep.has(k)) { v.node.remove(); nodes.delete(k); }
  let prev = null;
  for (const v of view) {
    let rec = nodes.get(v.key);
    if (rec && v.streaming && !same(rec.sig, v.sig) && Date.now() - rec.at < v.wait) {
      // Too soon to redraw the streaming reply: keep the old node and let a timer draw the newest text.
      if (!streamTimer) streamTimer = setTimeout(() => { streamTimer = 0; emit(); }, v.wait - (Date.now() - rec.at));
      prev = rec.node;
      continue;
    }
    if (!rec || !same(rec.sig, v.sig)) {
      const node = v.make(rec?.node);
      if (rec) { if (rec.node !== node) rec.node.replaceWith(node); } else feed.insertBefore(node, prev ? prev.nextSibling : feed.firstChild);
      rec = { node, sig: v.sig, at: Date.now() };
      nodes.set(v.key, rec);
    }
    prev = rec.node;
  }
  if (follow) pin();
  jump.hidden = follow || transcript.scrollHeight <= transcript.clientHeight + 8;
}

export function init() {
  files.load().then(emit);
  transcript.addEventListener('scroll', () => { follow = atEnd(); jump.hidden = follow; }, { passive: true });
  // The keyboard makes the transcript shorter: the newest message stays in view.
  new ResizeObserver(() => { if (follow) pin(); }).observe(transcript);
  jump.addEventListener('click', () => { follow = true; pin(); jump.hidden = true; });
}
