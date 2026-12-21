// The composer: the draft (kept per chat), staged attachments, voice input (speech.recognize), and the one action
// button (dictate, send or stop), plus the thin model line: the model button opens chat settings, the context figure opens the context sheet.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { call, on } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { state, current, save } from './state.js?v=18';
import { run, send, stop } from './run.js?v=18';
import { staged, takeStaged, unstage, addTextFile } from './attach.js?v=18';
import { labelOf } from './models.js?v=18';
import { contextPercent } from './compaction.js?v=18';
import { openSettings, openContext } from './sheets.js?v=18';
import { openAttach } from './photos.js?v=18';

const D = document;
const input = D.getElementById('input');
const action = D.getElementById('action');
const stagedEl = D.getElementById('staged');
const partial = D.getElementById('partial');
const line = D.getElementById('modelline');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
let bound = null;
let listening = false;

const autosize = () => { input.style.blockSize = 'auto'; input.style.blockSize = `${Math.min(input.scrollHeight, 160)}px`; };
const canSend = () => input.value.trim().length > 0 || staged.length > 0;

function paintAction() {
  const mode = run.busy ? 'stop' : listening ? 'stop-mic' : canSend() ? 'send' : 'mic';
  const name = { stop: 'square', 'stop-mic': 'square', send: 'chevron-right', mic: 'mic' }[mode];
  const label = { stop: 'Stop', 'stop-mic': 'Stop dictation', send: 'Send', mic: 'Dictate' }[mode];
  render(action, icon(name));
  action.setAttribute('aria-label', label);
  action.dataset.mode = mode;
}

async function dictate() {
  listening = true;
  paintAction();
  try {
    const r = await call('speech.recognize', {});
    input.value = `${input.value}${input.value && !/\s$/.test(input.value) ? ' ' : ''}${r.text}`;
    typed();
  } catch (e) {
    if (e.code !== 'cancelled') toast(e.message || 'Could not listen', { tone: 'error' });
  }
  listening = false;
  partial.hidden = true;
  paintAction();
}

function typed() {
  const chat = current();
  if (chat) { chat.draft = input.value; save(chat); }
  autosize();
  paintAction();
}

async function onAction() {
  const mode = action.dataset.mode;
  if (mode === 'stop') stop();
  else if (mode === 'stop-mic') call('speech.cancel').catch(() => undefined);
  else if (mode === 'send') {
    const text = input.value.trim();
    const atts = takeStaged();
    input.value = '';
    autosize();
    send(text, atts);
  } else dictate();
}

const stagedItem = (s) => html`<div class=${s.thumb ? 'ag-stg ag-stg-img' : 'ag-stg ag-stg-file'}>
  ${s.thumb ? html`<img class="ag-thumb-lg" alt=${s.name} src=${s.thumb} />` : html`${icon('file-text')}<span class="bb-caption ag-stg-name">${s.name}</span>`}
  <button class="ag-x" type="button" aria-label="Remove attachment" @click=${() => { unstage(s.id); sync(); }}>${icon('x')}</button></div>`;

export function sync() {
  const chat = current();
  if (!chat) return;
  if (chat.id !== bound) { bound = chat.id; input.value = chat.draft || ''; autosize(); }
  input.disabled = run.busy;
  input.placeholder = state.ws === 'home' ? 'Ask about your files…' : 'Ask for a change…';
  stagedEl.hidden = !staged.length;
  render(stagedEl, html`${repeat(staged, (s) => s.id, stagedItem)}`);
  const pct = contextPercent(chat);
  render(line, html`<div class="ag-ml"><button class="ag-ml-btn" type="button" aria-label="Chat settings" @click=${openSettings}>${icon('settings')}<span>${labelOf(chat.model)} · ${chat.effort}</span></button>${chat.contextTokens ? html`<button class="ag-ml-btn ag-ml-pct" type="button" aria-label="Context usage" data-hot=${pct >= 80 ? 'true' : 'false'} @click=${openContext}><span>${Math.max(pct, 1)}% context</span></button>` : null}</div>`);
  paintAction();
}

export function init() {
  input.addEventListener('input', typed);
  action.addEventListener('click', onAction);
  D.getElementById('attach').addEventListener('click', () => openAttach(sync));
  D.getElementById('textfile').addEventListener('change', async (e) => {
    for (const f of e.target.files) { try { await addTextFile(f); } catch (err) { toast('Could not read that file', { tone: 'error' }); } }
    e.target.value = '';
    sync();
  });
  on('speech.partial', (p) => { partial.hidden = !p?.text; partial.textContent = p?.text || ''; });
}
export const stateRef = state;
