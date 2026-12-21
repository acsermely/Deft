// The composer: draft (kept per workspace), attachments, the one action button (dictate, stop or send) and the model line.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { toast } from '/_barebone/v1/app.js';
import { request } from './client.js';
import { icon, run, cap, num } from './ui.js';
import { openMenu, closeMenu } from './menu.js';
import * as chat from './chat.js';

const D = document;
const input = D.getElementById('input');
const action = D.getElementById('action');
const attach = D.getElementById('attach');
const staged = D.getElementById('staged');
const partial = D.getElementById('partial');
const modelline = D.getElementById('modelline');

let boundTab = null;
let timer = 0;
let dirty = null; // { tabId, text } waiting for the debounce
const lastSent = new Map(); // tabId -> the draft text the page and host last agreed on; the host's value is news only when it differs
let ctx = { tab: null, snap: null };
let asked = false;
let focusSeen = 0;

const MAX_ROWS_PX = 160;

function autosize() {
  input.style.blockSize = 'auto';
  input.style.blockSize = `${Math.min(input.scrollHeight, MAX_ROWS_PX)}px`;
}

function flush() {
  if (!timer) return;
  clearTimeout(timer);
  timer = 0;
  if (dirty) {
    lastSent.set(dirty.tabId, dirty.text);
    request('setDraft', { tabId: dirty.tabId, text: dirty.text }).catch(() => undefined);
    dirty = null;
  }
}

function typed() {
  dirty = { tabId: boundTab, text: input.value };
  clearTimeout(timer);
  timer = setTimeout(flush, 250);
  autosize();
  paintAction();
}

const hasText = () => input.value.trim().length > 0;
const canSend = () => hasText() || (ctx.tab?.staged.length || 0) > 0;

function paintAction() {
  const { tab, snap } = ctx;
  if (!tab) return;
  const busy = tab.busy;
  const listening = snap.listening;
  let name = 'mic';
  let label = 'Dictate';
  if (busy) { name = 'square'; label = 'Stop'; }
  else if (listening) { name = 'square'; label = 'Stop dictation'; }
  else if (canSend()) { name = 'arrow-up'; label = 'Send'; }
  render(action, icon(name));
  action.setAttribute('aria-label', label);
  action.dataset.mode = name;
}

async function send() {
  const { tab, snap } = ctx;
  if (!tab || tab.busy) return;
  const text = input.value.trim();
  if (!text && !tab.staged.length) return;
  flush();
  chat.followNow();
  let res;
  try {
    res = await request('send', { tabId: tab.id, text });
  } catch (e) {
    toast(e.message || 'Could not send', { tone: 'error' });
    return;
  }
  // sent:false means another chat of this workspace is working: the host shows why, the text stays.
  if (res && res.sent === false) return;
  input.value = '';
  autosize();
  lastSent.set(tab.id, '');
  paintAction();
  // Barebone's own notification permission is only asked for here: the agent's "Finished" notices need it.
  if (!snap.notificationsAllowed && !asked) { asked = true; run('notifications.ask'); }
}

function onAction() {
  const { tab, snap } = ctx;
  if (!tab) return;
  if (tab.busy) run('stop');
  else if (snap.listening) run('voice.stop');
  else if (canSend()) send();
  else { flush(); run('voice.start', { tabId: tab.id }); }
}

function stagedItem(s, tab) {
  const remove = html`<button class="ag-x" type="button" aria-label="Remove attachment" @click=${() => run('attach.remove', { tabId: tab.id, id: s.id })}>${icon('x')}</button>`;
  if (s.kind === 'image' && typeof s.thumb === 'string' && /^(\/thumb\/|data:image\/)/.test(s.thumb)) {
    return html`<div class="ag-stg ag-stg-img"><img class="ag-thumb-lg" alt=${s.name || 'Image'} src=${s.thumb} />${remove}</div>`;
  }
  return html`<div class="ag-stg ag-stg-file">${icon(s.kind === 'pdf' ? 'file' : 'file-text')}<span class="bb-caption ag-stg-name">${s.name}</span>${remove}</div>`;
}

let stagedSig = '';
function paintStaged(tab) {
  const sig = tab.staged.map((s) => `${s.id}:${s.name}:${(s.thumb || '')}`).join('|') + tab.id;
  if (sig === stagedSig) return;
  stagedSig = sig;
  staged.hidden = tab.staged.length === 0;
  render(staged, html`${tab.staged.map((s) => stagedItem(s, tab))}`);
}

function attachMenu() {
  const { tab } = ctx;
  const pick = (kind) => { closeMenu(); run('attach.pick', { tabId: tab.id, kind }); };
  return html`<button type="button" @click=${() => pick('photos')}>${icon('image')}<span>Photos</span></button><button type="button" @click=${() => pick('files')}>${icon('folder')}<span>Files</span></button>`;
}

// ---- model line ----

function percentOf(tab, snap) {
  if (typeof tab.contextPercent === 'number') return Math.max(0, Math.min(100, Math.round(tab.contextPercent)));
  return Math.max(0, Math.min(100, Math.floor((tab.contextTokens * 100) / Math.max(1, snap.agent.contextWindow))));
}

const setting = (p) => run('settings.set', p);

function modelMenu() {
  const a = ctx.snap.agent;
  const cur = a.models.find((m) => m.id === a.model);
  return html`${repeat(a.models, (m) => m.id, (m) => html`<button type="button" role="menuitemradio" aria-checked=${m.id === a.model ? 'true' : 'false'} @click=${() => { closeMenu(); setting({ model: m.id }); }}><span class="ag-grow">${m.free ? `${m.label} (free)` : m.label}</span>${m.id === a.model ? icon('check') : null}</button>`)}${cur?.free && a.freeNote ? html`<p class="bb-footnote ag-menu-note">${a.freeNote}</p>` : null}`;
}

function effortMenu() {
  const a = ctx.snap.agent;
  return html`${repeat(a.efforts, (e) => e, (e) => html`<button type="button" role="menuitemradio" aria-checked=${e === a.effort ? 'true' : 'false'} @click=${() => { closeMenu(); setting({ effort: e }); }}><span class="ag-grow">${cap(e)}</span>${e === a.effort ? icon('check') : null}</button>`)}<hr class="ag-sep" /><label><span class="ag-grow">Fast</span><input class="bb-switch" type="checkbox" role="switch" aria-label="Fast" .checked=${a.fast} @change=${(ev) => setting({ fast: ev.target.checked })} /></label>`;
}

function contextMenu() {
  const { tab, snap } = ctx;
  const pct = percentOf(tab, snap);
  const win = Math.max(1, snap.agent.contextWindow);
  return html`<p class="bb-headline ag-menu-note">Context</p><p class="bb-footnote ag-menu-sub">${`${num(tab.contextTokens)} / ${num(win)}`}</p>${pct >= snap.agent.compactFromPercent ? html`<hr class="ag-sep" /><button type="button" ?disabled=${tab.busy} @click=${() => { closeMenu(); run('compact'); }}>${icon('sparkles')}<span>Compact</span></button>` : null}`;
}

const byMl = (k) => () => D.querySelector(`[data-ml="${k}"]`);
let mlSig = '';
function paintModelLine(tab, snap) {
  const a = snap.agent;
  const m = a.models.find((x) => x.id === a.model);
  const modelLabel = a.modelLabel || (m ? m.label : a.model.split('/').pop());
  const effort = cap(a.effort) + (a.fast ? ' · Fast' : '');
  const pct = percentOf(tab, snap);
  const hot = pct >= a.compactFromPercent;
  const sig = [modelLabel, effort, pct, hot, tab.busy].join('|');
  if (sig === mlSig) return;
  mlSig = sig;
  const dis = tab.busy;
  render(modelline, html`<div class="ag-ml"><div class="ag-ml-left"><button class="ag-ml-btn" type="button" data-ml="model" ?disabled=${dis} aria-haspopup="menu" @click=${() => openMenu(byMl('model'), modelMenu)}><span class="bb-truncate">${modelLabel}</span></button><span class="bb-caption ag-ml-dot" aria-hidden="true">·</span><button class="ag-ml-btn" type="button" data-ml="effort" ?disabled=${dis} aria-haspopup="menu" @click=${() => openMenu(byMl('effort'), effortMenu)}>${effort}</button></div><button class="ag-ml-btn ag-ml-pct" type="button" data-ml="context" data-hot=${hot ? 'true' : 'false'} aria-haspopup="menu" aria-label=${`Context ${pct}% full`} @click=${() => openMenu(byMl('context'), contextMenu, { end: true })}>${hot ? html`<span class="bb-badge" aria-hidden="true"></span>` : null}<span>${`${pct}%`}</span></button></div>`);
}

/** The menus read ctx; repainting them is main's job (refreshMenu), the data is current here. */

export function sync(tab, snap) {
  ctx = { tab, snap };
  if (tab.id !== boundTab) {
    flush();
    boundTab = tab.id;
    input.value = snap.drafts[tab.id] || '';
    lastSent.set(tab.id, input.value);
    stagedSig = '';
    autosize();
  } else if (!timer) {
    const host = snap.drafts[tab.id] || '';
    if (host !== (lastSent.get(tab.id) ?? '')) {
      // Changed from outside (dictation, a draft the agent proposed): show it and put the caret at its end.
      lastSent.set(tab.id, host);
      input.value = host;
      autosize();
    }
  }
  const off = tab.busy || snap.listening;
  input.disabled = off;
  input.placeholder = tab.busy ? 'Thinking…' : snap.listening ? 'Listening…' : 'Ask…';
  attach.disabled = tab.busy || tab.staged.length >= snap.maxAttachments;
  partial.hidden = !(snap.listening && snap.partial);
  partial.textContent = snap.partial;
  paintStaged(tab);
  paintAction();
  paintModelLine(tab, snap);
  if (snap.focusTick > focusSeen) {
    focusSeen = snap.focusTick;
    if (!input.disabled) input.focus();
  }
}

export function init() {
  input.addEventListener('input', typed);
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); if (canSend() && !ctx.tab?.busy) send(); }
  });
  action.addEventListener('click', onAction);
  attach.addEventListener('click', () => { if (ctx.tab) openMenu(attach, attachMenu); });
  addEventListener('pagehide', flush);
  addEventListener('visibilitychange', () => { if (document.hidden) flush(); });
}

/** Called before leaving a tab or the page so the last keystrokes reach the host. */
export const flushDraft = flush;
export const focusInput = () => input.focus();
