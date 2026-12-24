// Workspaces: the tab strip under the header (Home, one tab per open app, a + for the picker) and the picker sheet
// ("Open a workspace": create a new app, open an installed one, import a folder from Documents/myapps).
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { state, openWorkspace, closeWorkspace, showChat } from './state.js?v=37';
import { busyIn, statusIn, askingIn } from './runs.js?v=37';
import { mark } from './mark.js?v=37';
import { dev, explain, SLUG, SLUG_HINT, stagedFor, refreshStaged } from './develop.js?v=37';

const D = document;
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

function go(ws) {
  // A tab that says "Needs you" leads to the chat that asks, not to the one shown there last.
  const asking = askingIn(ws);
  if (asking) showChat(asking); else openWorkspace(ws);
  if (ws !== 'home') refreshStaged(ws);
}

// What the dot on a tab says.
const MARKS = { ask: { ask: true, label: 'Needs you' }, busy: { busy: true, label: 'Working' }, staged: { label: 'Has changes to apply' } };
let tabsSig = '';
let placed = '';

// A chevron over a faded end of the strip: there are more tabs that way, and a tap slides there.
const before = D.getElementById('wtabs-before');
const after = D.getElementById('wtabs-after');
const slide = (way) => strip.scrollBy({ left: way * strip.clientWidth * .7, behavior: 'smooth' });
before.addEventListener('click', () => slide(-1));
after.addEventListener('click', () => slide(1));

/** Marks the end of the strip that has more tabs beyond it: the fade (app.css) and the chevron. */
function markEdges() {
  const left = strip.scrollLeft;
  before.hidden = !strip.toggleAttribute('data-more-before', left > 2);
  after.hidden = !strip.toggleAttribute('data-more-after', left + strip.clientWidth < strip.scrollWidth - 2);
}
strip.addEventListener('scroll', markEdges, { passive: true });
new ResizeObserver(markEdges).observe(strip);

export function syncTabs() {
  const sig = `${state.open.join()}|${state.ws}|${state.open.map((s) => statusIn(s) || stagedFor(s).length).join()}`;
  if (sig === tabsSig) return;
  tabsSig = sig;
  const tab = (ws) => {
    const sel = ws === state.ws;
    const status = statusIn(ws);
    const say = MARKS[status || (ws !== 'home' && stagedFor(ws).length ? 'staged' : '')];
    const dot = say ? html`<span class=${`ag-wdot${say.busy ? ' bb-skeleton' : ''}`} data-live=${say.ask ? 'true' : null} role="img" aria-label=${say.label}></span>` : null;
    // Only the tab on screen can be closed, so the others need no room for an X and a tap on them cannot hit it.
    // While the agent works here the dot stands where the X was, as part of the tab: a slip of the finger must not close it.
    const busy = sel && ws !== 'home' && !!status;
    return html`<div class="ag-wtab" data-selected=${sel ? 'true' : null}><button class="ag-wtab-main" type="button" role="tab" aria-label=${ws === 'home' ? 'Home' : ws} aria-selected=${sel ? 'true' : 'false'} data-bb-press @click=${() => go(ws)}>${ws === 'home' ? mark('ag-mark') : html`<span class="bb-footnote ag-wtab-name">${ws}</span>`}${busy ? html`<span class="ag-wtab-slot">${dot}</span>` : dot}</button>${ws === 'home' || busy || !sel ? null : html`<button class="ag-wtab-x" type="button" aria-label=${`Close ${ws}`} @click=${() => { if (!busyIn(ws)) closeWorkspace(ws); }}>${icon('x')}</button>`}</div>`;
  };
  render(strip, html`${repeat(state.open, (s) => s, tab)}`);
  // Only when the tabs or the open one changed: a dot that changes must not pull the strip back while the user looks along it.
  const at = `${state.open.join()}|${state.ws}`;
  if (at !== placed) { placed = at; strip.querySelector('[data-selected]')?.scrollIntoView({ inline: 'nearest', block: 'nearest' }); }
  markEdges();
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
