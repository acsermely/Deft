// The sheets: chat history (switch, rename, delete with confirm), chat settings (recent models, effort, file-change
// approval), the model search, the context sheet (usage, cost, Compact) and the account (the key).
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { confirm, prompt, toast } from '/_barebone/v1/app.js';
import { state, chatsOf, current, select, newChat, remove, save, setSettings, emit } from './state.js?v=17';
import { EFFORTS, FREE_NOTE, find, recent, remember, loadCatalog, priceText, contextWindow, isKnownWindow } from './models.js?v=17';
import { run, compactChat } from './run.js?v=17';
import { contextPercent } from './compaction.js?v=17';
import { clearKey, saveKey } from './keys.js?v=17';

const D = document;
const sessionsSheet = D.getElementById('sheet-sessions');
const settingsSheet = D.getElementById('sheet-settings');
const modelsSheet = D.getElementById('sheet-models');
const contextSheet = D.getElementById('sheet-context');
const accountSheet = D.getElementById('sheet-account');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
const when = (t) => new Date(t).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
let pasted = '';

function paintSessions() {
  const rows = chatsOf().filter((c) => c.messages.length || c.id === state.id);
  const open = (c) => { select(c.id); sessionsSheet.close(); };
  const rename = async (c) => { const t = await prompt('Chat name', { value: c.title, ok: 'Rename' }); if (t?.trim()) { c.title = t.trim().slice(0, 60); save(c); emit(); } };
  const del = async (c) => { if (await confirm(`Delete "${c.title}"?`, { destructive: true, ok: 'Delete' })) await remove(c.id); };
  render(D.getElementById('sessions-body'), html`<div class="bb-group">${repeat(rows, (c) => c.id, (c) => html`<div class="bb-cell ag-srow">
    <button class="ag-srow-main" type="button" data-shown=${c.id === state.id ? 'true' : 'false'} @click=${() => open(c)}><span class="bb-body ag-srow-name bb-truncate">${c.title}</span><span class="bb-footnote">${when(c.updated)}</span></button>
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
  const ids = recent.includes(chat.model) ? recent : [chat.model, ...recent];
  render(D.getElementById('settings-body'), html`<div class="bb-stack">
    <div class="bb-stack"><span class="bb-subhead">Recent models</span>
    <div class="bb-group">${repeat(ids, (id) => id, (id) => { const m = find(id); return html`<button class="bb-cell" type="button" data-bb-press aria-pressed=${chat.model === id ? 'true' : 'false'} @click=${() => pick(id)}>
      <span class="bb-cell-body"><span class="bb-body bb-cell-title">${m.label}</span><span class="bb-footnote bb-cell-sub">${m.free ? 'Free' : 'Paid'}${m.vision ? ' · sees images' : ''}</span></span>${chat.model === id ? icon('check') : null}</button>`; })}
      <button class="bb-cell" type="button" data-bb-press @click=${openModels}><span class="bb-cell-body"><span class="bb-body bb-cell-title">Browse all models</span><span class="bb-footnote bb-cell-sub">Search everything on OpenRouter</span></span>${icon('chevron-right')}</button></div></div>
    ${find(chat.model).free ? html`<p class="bb-footnote">${FREE_NOTE}</p>` : null}
    <div class="bb-stack"><span class="bb-subhead">Reasoning effort</span>
      <div class="bb-segmented" role="tablist" aria-label="Reasoning effort">${repeat(EFFORTS, (e) => e, (e) => html`<button type="button" role="tab" aria-selected=${chat.effort === e ? 'true' : 'false'} @click=${() => setEffort(e)}>${e}</button>`)}</div></div>
    <div class="bb-group"><label class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Allow file changes for this chat</span><span class="bb-footnote bb-cell-sub">Skips the approval card. Deletes included.</span></span>
      <input class="bb-switch" type="checkbox" role="switch" aria-label="Allow file changes for this chat" .checked=${chat.allowEdits} @change=${(e) => { chat.allowEdits = e.target.checked; save(chat); }} /></label></div>
  </div>`);
}

export function openSettings() {
  paintSettings();
  settingsSheet.showModal();
}

// The model search. The list is fetched once per session (cached a day in storage); at most SHOWN rows are drawn.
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
    const { inPrice, outPrice, ...meta } = m;
    remember(meta);
    if (chat) { chat.model = m.id; setSettings({ model: m.id }); save(chat); }
    modelsSheet.close();
    emit();
    if (settingsSheet.open) paintSettings();
  };
  render(body, html`<div class="bb-stack"><p class="bb-footnote">${hits.length ? `${hits.length} model${hits.length === 1 ? '' : 's'}${hits.length > SHOWN ? `, showing the first ${SHOWN}. Type to narrow the list.` : ''}` : 'No model matches.'}</p>
    <div class="bb-group">${repeat(rows, (m) => m.id, (m) => html`<button class="bb-cell" type="button" data-bb-press aria-pressed=${chat?.model === m.id ? 'true' : 'false'} @click=${() => pick(m)}>
      <span class="bb-cell-body"><span class="bb-body bb-cell-title">${m.label}</span><span class="bb-footnote bb-cell-sub bb-truncate">${m.id}</span>
        <span class="bb-footnote bb-cell-sub">${priceText(m)}${m.contextLength ? ` · ${ctxText(m)}` : ''}${m.vision ? ' · sees images' : ''}</span></span>${chat?.model === m.id ? icon('check') : null}</button>`)}</div></div>`);
}

async function loadModels() {
  mq.error = '';
  mq.loading = true;
  paintModels();
  try { mq.all = await loadCatalog(); } catch (e) { mq.error = e.message || 'Could not load the model list.'; }
  mq.loading = false;
  paintModels();
}

export function openModels() {
  mq.q = '';
  D.getElementById('models-q').value = '';
  paintModels();
  modelsSheet.showModal();
  if (!mq.all) loadModels();
}

// The context sheet: how full the window is, what the chat cost, and Compact.
export function openContext() {
  const chat = current();
  if (!chat) return;
  const used = chat.contextTokens || 0;
  const win = contextWindow(chat.model);
  const pct = contextPercent(chat);
  render(D.getElementById('context-body'), html`<div class="bb-stack">
    <div class="bb-stack"><div class="ag-ctx-top"><span class="bb-title2">${pct}%</span><span class="bb-footnote">of the context window is used</span></div>
      <div class="bb-meter" role="meter" aria-label="Context used" aria-valuemin="0" aria-valuemax="100" aria-valuenow=${pct} data-tone=${pct >= 90 ? 'error' : pct >= 80 ? 'warning' : null} style=${`--bb-level:${pct / 100}`}><span></span></div>
      <p class="bb-footnote">${fmt(used)} of ${fmt(win)} tokens${isKnownWindow(chat.model) ? '' : ' (assumed window: this model did not say)'}</p></div>
    ${chat.cost ? html`<div class="bb-group"><div class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Cost so far</span></span><span class="bb-body">$${chat.cost < 1 ? chat.cost.toFixed(3) : chat.cost.toFixed(2)}</span></div></div>` : null}
    <div class="bb-stack"><p class="bb-footnote">Compacting summarises the older turns so the chat can go on in a smaller window.</p>
      <button class="bb-btn" type="button" ?disabled=${run.busy} @click=${async () => { contextSheet.close(); await compactChat(); }}>${icon('list')}Compact this chat</button>
      ${run.busy ? html`<p class="bb-footnote">Wait for the current reply to finish first.</p>` : null}</div>
  </div>`);
  contextSheet.showModal();
}

// The OpenRouter key and sign-out belong to the whole agent, not to one chat, so they get their own sheet behind the header gear.
function paintAccount() {
  const out = async () => { if (await confirm('Sign out and forget the key on this phone?', { destructive: true, ok: 'Sign out' })) { await clearKey(); state.signedIn = false; accountSheet.close(); emit(); } };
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
  // Done buttons and scrim taps are handled by the runtime sheet.js.
  D.getElementById('models-q').addEventListener('input', (e) => { mq.q = e.target.value; paintModels(); });
  D.getElementById('sess-new').addEventListener('click', () => { newChat(); sessionsSheet.close(); });
}
