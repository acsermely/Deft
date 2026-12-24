// The sheets: chat history (switch, rename, delete with confirm), chat settings (models, effort, asking
// first), the model search, the context sheet (usage, cost, Compact) and the account (the key).
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { confirm, prompt, toast } from '/_barebone/v1/app.js';
import { state, chatsOf, current, select, newChat, remove, save, setSettings, dropModel, emit, onChange } from './state.js?v=39';
import { MODELS, FREE_NOTE, find, recent, isSuggested, remember, forgetPick, loadCatalog, priceText, expiryText, effortsOf, effortFor, isGone, replacementFor, contextWindow, maxContext, contextShare, setContextShare, minShare, CONTEXT_STEPS, isKnownWindow } from './models.js?v=39';
import { compactChat, stop, stopAll } from './run.js?v=39';
import { runOf } from './runs.js?v=39';
import { contextPercent, usedTokens } from './compaction.js?v=39';
import { clearKey, saveKey } from './keys.js?v=39';
import { copy } from './clip.js?v=39';

const D = document;
const sessionsSheet = D.getElementById('sheet-sessions');
const settingsSheet = D.getElementById('sheet-settings');
const modelsSheet = D.getElementById('sheet-models');
const contextSheet = D.getElementById('sheet-context');
const accountSheet = D.getElementById('sheet-account');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
const when = (t) => new Date(t).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
let pasted = '';

const sessionRows = () => chatsOf().filter((c) => c.messages.length || c.id === state.id);
const stateOf = (c) => { const r = runOf(c); return !r ? '' : r.cards.length ? 'Needs you' : 'Working…'; };
const rowsKey = (rows) => JSON.stringify([state.id, rows.map((c) => [c.id, c.title, stateOf(c)])]);
let shownRows = '';

// The open history follows the state, but is drawn again only when its rows change: a streaming answer emits all the
// time, and a paint replaces the buttons under the user's finger.
function syncSessions() {
  if (sessionsSheet.open && rowsKey(sessionRows()) !== shownRows) paintSessions();
}

function paintSessions() {
  const rows = sessionRows();
  shownRows = rowsKey(rows);
  const open = (c) => { select(c.id); sessionsSheet.close(); };
  const rename = async (c) => { const t = await prompt('Chat name', { value: c.title, ok: 'Rename' }); if (t?.trim()) { c.title = t.trim().slice(0, 60); save(c); emit(); } };
  const del = async (c) => { if (await confirm(`Delete "${c.title}"?`, { destructive: true, ok: 'Delete' })) { stop(c); await remove(c.id); } };
  render(D.getElementById('sessions-body'), html`<div class="bb-group">${repeat(rows, (c) => c.id, (c) => html`<div class="bb-cell ag-srow">
    <button class="ag-srow-main" type="button" data-shown=${c.id === state.id ? 'true' : 'false'} @click=${() => open(c)}><span class="bb-body ag-srow-name bb-truncate">${c.title}</span><span class="bb-footnote">${stateOf(c) || when(c.updated)}</span></button>
    <button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" aria-label="Rename" @click=${() => rename(c)}>${icon('pencil')}</button>
    <button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" aria-label="Delete" @click=${() => del(c)}>${icon('trash-2')}</button></div>`)}</div>`);
}

export function openSessions() {
  paintSessions();
  sessionsSheet.showModal();
}

const fmt = (n) => Math.round(n).toLocaleString();
const ctxText = (m) => `${m.contextLength >= 1e6 ? `${+(m.contextLength / 1e6).toFixed(1)}M` : `${Math.round(m.contextLength / 1000)}K`} context`;

function paintSettings() {
  const chat = current();
  if (!chat) return;
  const pick = (id) => { chat.model = id; setSettings({ model: id }); save(chat); emit(); paintSettings(); };
  const setEffort = (e) => { chat.effort = e; setSettings({ effort: e }); save(chat); emit(); paintSettings(); };
  const setFast = (e) => { chat.fast = e.target.checked; setSettings({ fast: chat.fast }); save(chat); emit(); };
  const picked = recent.includes(chat.model) || isSuggested(chat.model) ? recent : [chat.model, ...recent];
  const efforts = effortsOf(chat.model);
  const effort = effortFor(chat.model, chat.effort);
  const gone = isGone(chat.model);
  const row = (id, cls = 'bb-cell') => { const m = find(id); return html`<button class=${cls} type="button" data-bb-press aria-pressed=${chat.model === id ? 'true' : 'false'} @click=${() => pick(id)}>
      <span class="bb-cell-body"><span class="bb-body bb-cell-title">${m.label}</span><span class="bb-footnote bb-cell-sub">${isGone(id) ? 'No longer on OpenRouter' : [priceText(m), m.vision && 'sees images', expiryText(m)].filter(Boolean).join(' · ')}</span></span>${chat.model === id ? icon('check') : null}</button>`; };
  const drop = (id) => { forgetPick(id); dropModel(id, chat.model); paintSettings(); };
  // The model this chat uses has its check mark where the others have the X.
  const pickRow = (id) => (chat.model === id ? row(id) : html`<div class="bb-cell ag-srow">${row(id, 'ag-srow-main ag-pick')}
      <button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" aria-label=${`Remove ${find(id).label} from your picks`} @click=${() => drop(id)}>${icon('x')}</button></div>`);
  render(D.getElementById('settings-body'), html`<div class="bb-stack">
    ${gone ? html`<div class="bb-stack"><p class="bb-footnote ag-err" role="alert">${find(chat.model).label} is no longer on OpenRouter.</p>
      <button class="bb-btn" type="button" @click=${() => pick(replacementFor(chat.model).id)}>Use ${replacementFor(chat.model).label}</button></div>` : null}
    ${efforts.length ? html`<div class="bb-stack"><span class="bb-subhead">Reasoning effort</span>
      <div class="bb-segmented ag-efforts" role="tablist" aria-label="Reasoning effort">${repeat(efforts, (e) => e, (e) => html`<button type="button" role="tab" aria-selected=${effort === e ? 'true' : 'false'} @click=${() => setEffort(e)}>${e}</button>`)}</div></div>` : null}
    <div class="bb-stack"><span class="bb-subhead">Suggested models</span>
    <div class="bb-group">${repeat(MODELS, (m) => m.id, (m) => row(m.id))}</div></div>
    <div class="bb-stack"><span class="bb-subhead">${picked.length ? 'Your picks' : 'Other models'}</span>
    <div class="bb-group">${repeat(picked, (id) => id, pickRow)}
      <button class="bb-cell" type="button" data-bb-press @click=${openModels}><span class="bb-cell-body"><span class="bb-body bb-cell-title">Browse all models</span><span class="bb-footnote bb-cell-sub">Every OpenRouter model the Agent can use</span></span>${icon('chevron-right')}</button></div></div>
    ${find(chat.model).free ? html`<p class="bb-footnote">${FREE_NOTE}</p>` : null}
    <div class="bb-group"><label class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Fast mode</span><span class="bb-footnote bb-cell-sub">Uses the fastest provider. Can cost over 10 times more.</span></span>
      <input class="bb-switch" type="checkbox" role="switch" aria-label="Fast mode" .checked=${!!chat.fast} @change=${setFast} /></label>
    <label class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Ask before changes</span><span class="bb-footnote bb-cell-sub">Shows each file change and each new website first. Off, you can undo file changes.</span></span>
      <input class="bb-switch" type="checkbox" role="switch" aria-label="Ask before changes" .checked=${!!state.settings.askFirst} @change=${(e) => setSettings({ askFirst: e.target.checked })} /></label></div>
  </div>`);
}

export function openSettings() {
  paintSettings();
  settingsSheet.showModal();
}

// The model search. The list comes from models.js; at most SHOWN rows are drawn.
const SHOWN = 100;
const mq = { all: null, error: '', q: '', loading: false };

function paintModels() {
  const chat = current();
  const body = D.getElementById('models-list');
  if (mq.error) {
    render(body, html`<div class="bb-stack"><p class="bb-footnote ag-err" role="alert">${mq.error}</p>
      <div class="ag-row"><button class="bb-btn" type="button" @click=${loadModels}>Try again</button><button class="bb-btn bb-btn-ghost" type="button" @click=${() => { mq.error = ''; paintModels(); }}>Dismiss</button></div></div>`);
    return;
  }
  if (!mq.all) return render(body, html`<p class="bb-footnote">${mq.loading ? 'Loading models…' : ''}</p>`);
  const q = mq.q.trim().toLowerCase();
  const hits = q ? mq.all.filter((m) => m.id.toLowerCase().includes(q) || m.label.toLowerCase().includes(q)) : mq.all;
  const rows = hits.slice(0, SHOWN);
  const pick = (m) => {
    remember(m);
    if (chat) { chat.model = m.id; setSettings({ model: m.id }); save(chat); }
    modelsSheet.close();
    emit();
    if (settingsSheet.open) paintSettings();
  };
  render(body, html`<div class="bb-stack"><p class="bb-footnote">${hits.length ? `${hits.length} model${hits.length === 1 ? '' : 's'}${hits.length > SHOWN ? `, showing the first ${SHOWN}. Type to narrow the list.` : ''}` : 'No model matches.'}</p>
    <div class="bb-group">${repeat(rows, (m) => m.id, (m) => html`<button class="bb-cell" type="button" data-bb-press aria-pressed=${chat?.model === m.id ? 'true' : 'false'} @click=${() => pick(m)}>
      <span class="bb-cell-body"><span class="bb-body bb-cell-title">${m.label}</span><span class="bb-footnote bb-cell-sub bb-truncate">${m.id}</span>
        <span class="bb-footnote bb-cell-sub">${priceText(m)}${m.contextLength ? ` · ${ctxText(m)}` : ''}${m.vision ? ' · sees images' : ''}${m.expires ? ` · ${expiryText(m)}` : ''}</span></span>${chat?.model === m.id ? icon('check') : null}</button>`)}</div></div>`);
}

async function loadModels() {
  mq.error = '';
  mq.loading = true;
  if (!mq.all) paintModels();
  try { mq.all = await loadCatalog(); } catch (e) { mq.error = e.message || 'Could not load the model list.'; }
  mq.loading = false;
  paintModels();
}

export function openModels() {
  mq.q = '';
  D.getElementById('models-q').value = '';
  paintModels();
  modelsSheet.showModal();
  loadModels(); // at once when a list is known
}

// The context sheet: how full the window is with Compact on the token line, the limit, and what the chat cost.
const tokens = (n) => ctxText({ contextLength: n }).replace(' context', '');

// The parts that follow the slider. The slider itself is only updated, never drawn again: a new element would end the drag.
function paintLimit() {
  const chat = current();
  if (!chat) return;
  const win = contextWindow(chat.model);
  const pct = contextPercent(chat);
  const share = contextShare(chat.model);
  const least = minShare(chat.model);
  const slider = D.getElementById('ctx-share');
  slider.value = share;
  slider.disabled = least === 100;
  slider.style.setProperty('--bb-value', `${share}%`);
  slider.setAttribute('aria-valuetext', `${share}% of the model's maximum`);
  render(D.getElementById('ctx-used'), html`<div class="bb-stack"><div class="ag-ctx-top"><span class="bb-title2">${pct}%</span><span class="bb-footnote">of the context limit is used</span></div>
      <div class="bb-meter" role="meter" aria-label="Context used" aria-valuemin="0" aria-valuemax="100" aria-valuenow=${pct} data-tone=${pct >= 90 ? 'error' : pct >= 80 ? 'warning' : null} style=${`--bb-level:${pct / 100}`}><span></span></div>
      <div class="ag-ctx-head"><p class="bb-footnote">${fmt(usedTokens(chat))} of ${fmt(win)} tokens${isKnownWindow(chat.model) ? '' : ' (assumed window: this model did not say)'}</p>
        <button class="bb-btn bb-btn-sm" data-primary type="button" ?disabled=${!!runOf(chat)} @click=${() => { contextSheet.close(); compactChat(); }}>Compact</button></div>
      ${runOf(chat) ? html`<p class="bb-footnote">Wait for the current reply to finish before compacting.</p>` : null}</div>`);
  D.getElementById('ctx-size').textContent = `${tokens(win)} of ${tokens(maxContext(chat.model))}`;
  render(D.getElementById('ctx-steps'), html`${repeat(CONTEXT_STEPS, (s) => s, (s) => html`<span class="bb-footnote" data-on=${s === share ? 'true' : 'false'} data-off=${s < least ? 'true' : 'false'}>${s}%</span>`)}`);
}

function paintContext() {
  const chat = current();
  if (!chat) return;
  const label = find(chat.model).label;
  // A step below the least one goes back to it: paintLimit puts the slider there.
  const setShare = (e) => { setContextShare(chat.model, Number(e.target.value)); emit(); paintLimit(); };
  render(D.getElementById('context-body'), html`<div class="bb-stack">
    <div id="ctx-used"></div>
    <div class="bb-stack"><div class="ag-ctx-head"><label class="bb-subhead" for="ctx-share">Context limit</label><span class="bb-footnote" id="ctx-size"></span></div>
      <input class="bb-slider" id="ctx-share" type="range" min="0" max="100" step="25" @input=${setShare} />
      <div class="ag-ctx-steps" id="ctx-steps" aria-hidden="true"></div>
      <p class="bb-footnote">${minShare(chat.model) === 100 ? `${label} is small, so the Agent uses all of it.` : `Saved for ${label}. Crossed-out steps are too small to work in. A lower limit summarises older turns sooner and costs less.`}</p></div>
    ${chat.cost ? html`<div class="bb-group"><div class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Cost so far</span></span><span class="bb-body">$${chat.cost < 1 ? chat.cost.toFixed(3) : chat.cost.toFixed(2)}</span></div></div>` : null}
    ${chat.steps?.length ? html`<div class="bb-stack"><button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" @click=${() => copy(JSON.stringify({ id: chat.id, workspace: chat.workspace, steps: chat.steps }, null, 2))}>Copy step log</button></div>` : null}
  </div>`);
  paintLimit();
}

export function openContext() {
  if (!current()) return;
  paintContext();
  contextSheet.showModal();
}

// The OpenRouter key and sign-out belong to the whole agent, not to one chat, so they get their own sheet behind the header gear.
function paintAccount() {
  const out = async () => { if (await confirm('Sign out and forget the key on this phone?', { destructive: true, ok: 'Sign out' })) { stopAll(); await clearKey(); state.signedIn = false; accountSheet.close(); emit(); } };
  const replace = async (e) => {
    e.preventDefault();
    if (!pasted.trim()) return;
    try { await saveKey(pasted); pasted = ''; toast('Key saved'); paintAccount(); } catch (err) { toast(err.message || 'Could not store the key', { tone: 'error' }); }
  };
  render(D.getElementById('account-body'), html`<div class="bb-stack">
    <form class="bb-stack" @submit=${replace}><label class="bb-subhead" for="newkey">Replace the OpenRouter key</label>
      <input class="bb-input" id="newkey" type="password" autocomplete="off" spellcheck="false" placeholder="sk-or-…" .value=${pasted} @input=${(e) => { pasted = e.target.value; }} />
      <button class="bb-btn" type="submit">Save key</button></form>
    <button class="bb-btn" type="button" data-tone="destructive" @click=${out}>${icon('log-out')}Sign out</button>
  </div>`);
}

export function openAccount() {
  paintAccount();
  accountSheet.showModal();
}

export function initSheets() {
  onChange(syncSessions);
  // Done buttons and scrim taps are handled by the runtime sheet.js.
  D.getElementById('models-q').addEventListener('input', (e) => { mq.q = e.target.value; paintModels(); });
  D.getElementById('sess-new').addEventListener('click', () => { newChat(); sessionsSheet.close(); });
}
