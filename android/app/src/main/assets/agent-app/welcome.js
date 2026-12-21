// The screen of an empty tab: pick a workspace or make one. Also the signed-out screen.
import { html, render } from '/_barebone/v1/dom.js';
import { icon, run } from './ui.js';
import { request } from './client.js';

const D = document;
const el = D.getElementById('welcome');
const signinEl = D.getElementById('signin');

let naming = false;
let name = '';
let nameError = '';
let userShowAll = null; // null: the default; the user's own open/closed choice wins
let ctx = null;
let sig = '';

function pick(slug) {
  run('bind', { tabId: ctx.tab.id, slug });
}

async function create() {
  const raw = name.trim();
  if (!raw) return;
  try {
    await request('createWorkspace', { name: raw });
    naming = false;
    name = '';
    nameError = '';
  } catch (e) {
    nameError = e.message || 'Could not create the workspace';
  }
  paint();
}

function rowTpl(w) {
  const path = w.path || `/${w.slug}`;
  return html`<button class="bb-cell" type="button" data-bb-press @click=${() => pick(w.slug)}><span class="bb-cell-body"><span class="bb-body bb-cell-title bb-truncate">${w.name}</span></span><span class="bb-footnote bb-cell-value ag-path">${path}</span></button>`;
}

function paint() {
  if (!ctx) return;
  const { snap } = ctx;
  const ws = snap.workspaces;
  const recent = ws.recent || [];
  const shared = ws.shared.folders;
  const rest = [...ws.all.filter((w) => !recent.some((r) => r.slug === w.slug)).map((w) => ({ w })), ...shared.map((w) => ({ w }))]
    .sort((a, b) => a.w.name.toLowerCase().localeCompare(b.w.name.toLowerCase()));
  const showAll = userShowAll ?? (recent.length === 0 || shared.length > 0);
  const none = rest.length === 0 && recent.length === 0;
  render(el, html`<div class="ag-welcome-in"><h1 class="bb-title2">Open a workspace</h1><div class="bb-cluster"><button class="bb-btn" type="button" id="ws-new" aria-expanded=${naming ? 'true' : 'false'} @click=${() => { naming = !naming; nameError = ''; paint(); if (naming) D.getElementById('ws-name')?.focus(); }}>${icon('plus')}New workspace</button></div>${naming ? html`<form class="ag-newws" @submit=${(e) => { e.preventDefault(); create(); }}><label class="bb-subhead" for="ws-name">Folder name</label><div class="ag-newws-row"><input class="bb-input" id="ws-name" type="text" autocomplete="off" autocapitalize="none" spellcheck="false" enterkeyhint="done" aria-invalid=${nameError ? 'true' : 'false'} .value=${name} @input=${(e) => { const v = e.target.value.toLowerCase().replace(/ /g, '-'); e.target.value = v; name = v; const b = D.getElementById('ws-create'); if (b) b.disabled = !v.trim(); if (nameError) { nameError = ''; paint(); } }} /><button class="bb-btn" id="ws-create" data-primary type="submit" ?disabled=${!name.trim()}>Create</button></div>${nameError ? html`<div class="bb-alert" data-tone="error" role="alert">${icon('circle-alert')}<span class="bb-body">${nameError}</span></div>` : html`<p class="bb-footnote">Lowercase letters, digits and dashes</p>`}</form>` : null}${recent.length ? html`<div class="ag-sec"><h2 class="bb-labelMono">Recent</h2><div class="bb-group">${recent.map((w) => rowTpl(w))}</div></div>` : null}${none ? html`<p class="bb-subhead">No workspaces yet. Create one, or ask the Home agent for an app.</p>` : null}${rest.length ? html`<div class="ag-sec"><button class="ag-sec-toggle" type="button" id="ws-all" aria-expanded=${showAll ? 'true' : 'false'} @click=${() => { userShowAll = !showAll; paint(); }}>${icon(showAll ? 'chevron-down' : 'chevron-right')}<span class="bb-labelMono">All workspaces</span></button>${showAll ? html`<div class="bb-group">${rest.map((r) => rowTpl(r.w))}</div>` : null}</div>` : null}</div>`);
}

export function syncWelcome(tab, snap) {
  ctx = { tab, snap };
  const s = JSON.stringify([tab.id, snap.workspaces]);
  if (s !== sig) { sig = s; paint(); }
}

let signSig = '';
export function syncSignin(snap) {
  if (signSig === 'x') return;
  signSig = 'x';
  render(signinEl, html`<div class="bb-empty ag-signin">${icon('user')}<h1 class="bb-title3">Sign in to use the agent</h1><p class="bb-subhead">Sign in with OpenRouter to use the agent. The free model works without paying.</p><button class="bb-btn bb-btn-lg" data-primary type="button" @click=${() => run('signIn')}>Sign in with OpenRouter</button><button class="bb-btn bb-btn-soft" type="button" @click=${() => run('pasteKey')}>Paste a key</button><p class="bb-footnote">Already have an OpenRouter API key? Paste it instead. It is stored encrypted on this device.</p></div>`);
}
