// Workspaces: the tab strip under the header (Home, one tab per open app, a + for the picker) and the picker sheet
// ("Open a workspace": create a new app, open an installed one, import a folder from Documents/myapps).
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { toast } from '/_barebone/v1/app.js';
import { state, openWorkspace, closeWorkspace } from './state.js?v=18';
import { run } from './run.js?v=18';
import { dev, explain, SLUG, SLUG_HINT, stagedFor, refreshStaged } from './develop.js?v=18';

const D = document;
// The Barebone mark (the launcher's notification icon): Home is the launcher's own workspace.
const homeMark = () => html`<svg class="ag-mark" viewBox="0 0 60 60" aria-hidden="true" fill="currentColor"><g transform="translate(6 6)"><path d="M2,6 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M20,6 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M38,6 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M2,24 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M20,24 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M38,24 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M2,42 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M20,42 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z"/><path fill-rule="evenodd" d="M32,42 a10,10 0 1,0 20,0 a10,10 0 1,0 -20,0 Z M38.792,38.545 A1.555,1.555 0 0,1 40.99,36.346 L45.545,40.901 A1.555,1.555 0 0,1 45.545,43.099 L40.99,47.654 A1.555,1.555 0 0,1 38.792,45.455 L42.247,42 Z"/></g></svg>`;
const strip = D.getElementById('wtabs');
// The Apps button sits in the top row's fixed end, next to the gear, so it never moves with the tabs.
D.getElementById('apps').addEventListener('click', () => openPicker());
const sheet = D.getElementById('sheet-workspaces');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
const when = (t) => (t ? new Date(t).toLocaleDateString([], { month: 'short', day: 'numeric' }) : '');
let apps = [];
let loading = false;
let failure = '';
let slugText = '';
let slugError = '';
let importError = '';
let importSlug = '';
let access = { granted: true, available: true };
let noteFlash = false;
let noteError = '';
let working = false;

/** Switching is blocked while a turn runs: its approval cards and tools belong to one chat. */
function go(ws) {
  if (run.busy && ws !== state.ws) { toast('Wait for the agent to finish, or stop it first'); return; }
  openWorkspace(ws);
  if (ws !== 'home') refreshStaged(ws);
}

let tabsSig = '';
export function syncTabs() {
  const sig = `${state.open.join()}|${state.ws}|${state.open.map((s) => stagedFor(s).length).join()}`;
  if (sig === tabsSig) return;
  tabsSig = sig;
  const tab = (ws) => {
    const sel = ws === state.ws;
    const dot = ws !== 'home' && stagedFor(ws).length ? html`<span class="ag-wdot" aria-label="Has changes to apply"></span>` : null;
    return html`<div class="ag-wtab" data-selected=${sel ? 'true' : null}><button class="ag-wtab-main" type="button" role="tab" aria-label=${ws === 'home' ? 'Home' : ws} aria-selected=${sel ? 'true' : 'false'} data-bb-press @click=${() => go(ws)}>${ws === 'home' ? homeMark() : html`<span class="bb-subhead ag-wtab-name">${ws}</span>`}${dot}</button>${ws === 'home' ? null : html`<button class="ag-wtab-x" type="button" aria-label=${`Close ${ws}`} @click=${() => { if (run.busy && sel) toast('Wait for the agent to finish, or stop it first'); else closeWorkspace(ws); }}>${icon('x')}</button>`}</div>`;
  };
  render(strip, html`${repeat(state.open, (s) => s, tab)}`);
  strip.querySelector('[data-selected]')?.scrollIntoView({ inline: 'nearest', block: 'nearest' });
}

async function load() {
  loading = true;
  failure = '';
  paint();
  // An older launcher has no importAccess: assume access, so importing behaves as it did.
  const gate = dev('importAccess').catch(() => ({ granted: true, available: true }));
  try { apps = (await dev('list')).sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0)); } catch (e) { failure = explain(e); apps = []; }
  access = await gate;
  loading = false;
  paint();
}

export function openPicker() {
  slugError = '';
  importError = '';
  importSlug = '';
  paint();
  sheet.showModal();
  load();
}

async function create(e) {
  e.preventDefault();
  const name = slugText.trim();
  if (!SLUG.test(name)) { slugError = SLUG_HINT; paint(); return; }
  working = true; slugError = ''; paint();
  try {
    const r = await dev('create', { name });
    slugText = '';
    sheet.close();
    go(r.slug || name);
  } catch (err) { slugError = explain(err); }
  working = false;
  paint();
}

async function pick(a) {
  if (a.installed) { sheet.close(); go(a.slug); return; }
  if (!access.granted) { showNote(); return; }
  working = true; importError = ''; importSlug = a.slug; paint();
  try {
    await dev('import', { slug: a.slug });
    sheet.close();
    go(a.slug);
  } catch (err) { importError = explain(err); }
  working = false;
  paint();
}

/** Scrolls to the access note and flashes it, instead of letting an import fail without a way to fix it. */
function showNote() {
  noteFlash = true;
  paint();
  D.getElementById('ws-note')?.scrollIntoView({ block: 'center', behavior: 'smooth' });
  setTimeout(() => { noteFlash = false; paint(); }, 1600);
}

/** Called straight from the button's click: allowImport needs the user's tap. */
async function turnOn() {
  noteError = '';
  try { access = { ...access, granted: !!(await dev('allowImport')).granted }; } catch (e) { noteError = explain(e); }
  await load();
}

const rowCell = (a) => html`<button class="bb-cell" type="button" data-bb-press ?disabled=${working} @click=${() => pick(a)}>
  ${icon(a.installed ? 'layout-grid' : 'folder')}
  <span class="bb-cell-body"><span class="bb-body bb-cell-title bb-truncate">${a.name || a.slug}</span><span class="bb-footnote bb-cell-sub">${a.installed ? `Updated ${when(a.updatedAt)}${state.open.includes(a.slug) ? ' · open' : ''}` : 'Tap to import'}</span></span>
  ${icon('chevron-right')}</button>`;

const row = (a) => html`<div class="ag-wsrow">${rowCell(a)}${importError && importSlug === a.slug ? html`<div class="bb-alert" data-tone="error" role="alert"><span class="bb-body ag-alert-body">${importError}</span><button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" @click=${() => { importError = ''; importSlug = ''; paint(); }}>Dismiss</button></div>` : null}</div>`;

function paint() {
  const installed = apps.filter((a) => a.installed);
  const pending = apps.filter((a) => !a.installed);
  const recent = installed.slice(0, 3);
  const rest = installed.filter((a) => !recent.includes(a));
  render(D.getElementById('ws-body'), html`<div class="bb-stack">
    <form class="bb-stack" @submit=${create} novalidate>
      <label class="bb-subhead" for="ws-slug">New workspace</label>
      <div class="ag-newrow"><input class="bb-input ag-grow" id="ws-slug" autocomplete="off" autocapitalize="none" spellcheck="false" maxlength="40" placeholder="my-app" aria-describedby="ws-hint" .value=${slugText} @input=${(e) => { slugText = e.target.value.toLowerCase(); slugError = ''; }} />
        <button class="bb-btn" type="submit" data-primary ?disabled=${working}>Create</button></div>
      <p class="bb-footnote" id="ws-hint" data-error=${slugError ? 'true' : null}>${slugError || SLUG_HINT}</p>
    </form>
    ${failure ? html`<div class="bb-alert" role="alert"><span class="bb-body ag-alert-body">${failure}</span><button class="bb-btn" type="button" @click=${load}>Try again</button></div>` : null}
        ${loading ? html`<p class="bb-footnote">Loading apps…</p>` : null}
    ${recent.length ? html`<span class="bb-subhead">Recent</span><div class="bb-group">${repeat(recent, (a) => a.slug, row)}</div>` : null}
    ${rest.length ? html`<span class="bb-subhead">${recent.length ? 'All' : 'Apps'}</span><div class="bb-group">${repeat(rest, (a) => a.slug, row)}</div>` : null}
    ${pending.length ? html`<span class="bb-subhead">In Documents/myapps</span>
      ${!access.granted ? html`<div class="bb-alert ag-wsnote" id="ws-note" data-flash=${noteFlash ? 'true' : null}><span class="bb-body ag-alert-body">Barebone needs All files access to copy these apps.${noteError ? html`<span class="bb-footnote" data-error="true">${noteError}</span>` : null}</span><button class="bb-btn" type="button" data-primary @click=${turnOn}>Turn on</button></div>` : null}
      <div class="bb-group">${repeat(pending, (a) => a.slug, row)}</div>` : null}
    ${!loading && !failure && !apps.length ? html`<p class="bb-footnote">No apps yet. Create one above.</p>` : null}
  </div>`);
}
