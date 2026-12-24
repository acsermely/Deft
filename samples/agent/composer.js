// The composer: the draft (kept per chat), staged attachments, voice input (speech.recognize), and the one action
// button (dictate, send or stop), plus the thin model line: the model button opens chat settings, the context figure opens the context sheet.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { call, on, supports } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { state, current, save } from './state.js?v=38';
import { send, stop } from './run.js?v=38';
import { runOf } from './runs.js?v=38';
import { staged, takeStaged, unstage, addTextFile } from './attach.js?v=38';
import { labelOf, effortFor, isGone } from './models.js?v=38';
import { contextPercent } from './compaction.js?v=38';
import { openSettings, openContext } from './sheets.js?v=38';
import { openAttach } from './photos.js?v=38';

const D = document;
const input = D.getElementById('input');
const action = D.getElementById('action');
const stagedEl = D.getElementById('staged');
const line = D.getElementById('modelline');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
// What each element shows now. `render` makes every element anew, and a new icon is blank until its drawing is loaded, so
// drawing the same thing on every frame of a reply makes the icons blink (seen in WebKitGTK).
const shows = new Map();
const changed = (el, what) => shows.get(el) !== what && !!shows.set(el, what);
let bound = null;
let percent = {};
// Dictation: null, or { ready, before, heard, chat }. `before` is the text the box held when it began.
let mic = null;

const autosize = () => { input.style.blockSize = 'auto'; input.style.blockSize = `${Math.min(input.scrollHeight, 160)}px`; };
const canSend = () => input.value.trim().length > 0 || staged.length > 0;

function paintAction() {
  const mode = runOf(current()) ? 'stop' : mic ? (mic.ready ? 'stop-mic' : 'wait-mic') : canSend() ? 'send' : 'mic';
  const name = { 'wait-mic': 'mic', send: 'chevron-right', mic: 'mic' }[mode];
  const label = { stop: 'Stop', 'stop-mic': 'Finish dictation', 'wait-mic': 'Starting the microphone', send: 'Send', mic: 'Dictate' }[mode];
  if (changed(action, `${name}`)) render(action, name ? icon(name) : html`<span class="ag-stop" aria-hidden="true"></span>`);
  action.setAttribute('aria-label', label);
  action.dataset.mode = mode;
}

// The words show in the box as they are recognised, after what was there; they stay when listening ends early.
function heard(text) {
  mic.heard = text;
  if (current() !== mic.chat) return;
  input.value = joined(mic);
  autosize();
}

const joined = (m) => `${m.before}${m.before && m.heard && !/\s$/.test(m.before) ? ' ' : ''}${m.heard}`;

async function dictate() {
  const m = { ready: !supports('speech.listening'), before: input.value, heard: '', chat: current() };
  mic = m;
  input.readOnly = true;
  sync();
  try {
    const r = await call('speech.recognize', {});
    if (r.text) m.heard = r.text;
  } catch (e) {
    if (e.code !== 'cancelled') toast(e.message || 'Could not listen', { tone: 'error' });
  }
  mic = null;
  input.readOnly = false;
  // Another chat may be open by now: the words belong to the one they were spoken in.
  if (m.heard && m.chat) { m.chat.draft = joined(m); save(m.chat); }
  if (m.heard && current() === m.chat) { input.value = joined(m); autosize(); }
  sync();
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
  // Finish keeps the words; a tap before the microphone is on calls the whole thing off. An older launcher only has cancel.
  else if (mode === 'stop-mic') (supports('speech.finish') ? call('speech.finish') : call('speech.cancel')).catch(() => undefined);
  else if (mode === 'wait-mic') call('speech.cancel').catch(() => undefined);
  else if (mode === 'send') {
    // What was typed stays in the box when the turn cannot start.
    if (!send(input.value.trim(), [...staged])) return;
    takeStaged();
    input.value = '';
    autosize();
  } else dictate();
}

const stagedItem = (s) => html`<div class=${s.thumb ? 'ag-stg ag-stg-img' : 'ag-stg ag-stg-file'}>
  ${s.thumb ? html`<img class="ag-thumb-lg" alt=${s.name} src=${s.thumb} />` : html`${icon('file-text')}<span class="bb-caption ag-stg-name">${s.name}</span>`}
  <button class="ag-x" type="button" aria-label="Remove attachment" @click=${() => { unstage(s.id); sync(); }}>${icon('x')}</button></div>`;

export function sync() {
  const chat = current();
  if (!chat) return;
  if (chat.id !== bound) { bound = chat.id; input.value = chat.draft || ''; autosize(); }
  input.disabled = !!runOf(chat);
  input.placeholder = mic?.ready ? 'Listening…' : state.ws === 'home' ? 'Describe an app to build…' : 'Ask for a change…';
  stagedEl.hidden = !staged.length;
  render(stagedEl, html`${repeat(staged, (s) => s.id, stagedItem)}`);
  // It adds up the whole chat, and this runs on every frame of a reply: once a second is enough then.
  if (percent.chat !== chat || !runOf(chat) || Date.now() - percent.at > 1000) percent = { chat, at: Date.now(), pct: contextPercent(chat) };
  const { pct } = percent;
  const model = [labelOf(chat.model), isGone(chat.model) ? 'not available' : effortFor(chat.model, chat.effort), chat.fast && 'fast'].filter(Boolean).join(' · ');
  const used = chat.contextTokens ? Math.max(pct, 1) : 0;
  if (changed(line, `${model}|${used}|${pct >= 80}`)) render(line, html`<div class="ag-ml"><button class="ag-ml-btn" type="button" aria-label="Chat settings" @click=${openSettings}>${icon('settings')}<span>${model}</span></button><button class="ag-ml-btn ag-ml-pct" type="button" aria-label="Context usage" data-hot=${pct >= 80 ? 'true' : 'false'} @click=${openContext}><span>${used}% context</span></button></div>`);
  paintAction();
}

// What the launcher's agent bar asked for (`#ask` or `#listen` on the address): put the cursor in the box, or listen.
export function start(what) {
  if (what === 'listen' && !runOf(current()) && !mic && supports('speech.recognize')) dictate();
  else if (!input.disabled && !mic) input.focus();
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
  on('speech.listening', () => { if (mic) { mic.ready = true; sync(); } });
  on('speech.partial', (p) => { if (mic && p?.text) heard(p.text); });
}
