// The workspace tabs (Home plus one per app), and the buttons at the end of the header.
import { html, render } from '/_barebone/v1/dom.js';
import { icon, run, busyMark, unreadDot } from './ui.js';
import * as store from './store.js';
import { openMenu, closeMenu } from './menu.js';

const D = document;
const tabsEl = D.getElementById('tabs');
const endEl = D.getElementById('head-end');

let sig = '';
let endSig = '';
let ctx = null;

function tabTpl(t, selectedId) {
  const home = store.isHome(t);
  const sel = t.id === selectedId;
  const mark = t.busy ? busyMark() : (t.pending || t.hasProposal || t.unread) ? unreadDot() : null;
  return html`<div class="ag-tab" data-selected=${sel ? 'true' : null} data-id=${t.id}><button class="ag-tab-main" type="button" role="tab" aria-selected=${sel ? 'true' : 'false'} data-bb-press @click=${() => { if (!sel) run('select', { id: t.id }); }}>${home ? icon('house') : null}<span class=${home ? 'bb-visually-hidden' : 'bb-subhead ag-tab-title'}>${home ? 'Home' : t.title}</span>${mark}</button>${home ? null : html`<button class="ag-tab-x" type="button" aria-label=${`Close ${t.title}`} @click=${() => run('close', { tabId: t.id })}>${icon('x')}</button>`}</div>`;
}

function moreMenu() {
  const { tab, snap } = ctx;
  const slug = snap.previewSlug;
  return html`${slug ? html`<button type="button" @click=${() => { closeMenu(); run('app.open', { slug }); }}>${icon('external-link')}<span>Open app</span></button>` : null}<button type="button" @click=${() => { closeMenu(); run('open.settings'); }}>${icon('settings')}<span>Agent settings</span></button>`;
}

export function sync(snap) {
  const tab = store.currentTab();
  ctx = { tab, snap };
  const s = snap.tabs.map((t) => `${t.id}\t${t.title}\t${t.busy}${t.pending}${t.hasProposal}${t.unread}${t.empty}`).join('\n') + `\n${snap.selectedId}`;
  if (s !== sig) {
    sig = s;
    render(tabsEl, html`${snap.tabs.map((t) => tabTpl(t, tab?.id))}<button class="bb-btn bb-btn-ghost ag-add" type="button" aria-label="New workspace" @click=${() => run('openEmpty')}>${icon('plus')}</button>`);
    D.querySelector('.ag-tab[data-selected]')?.scrollIntoView({ inline: 'nearest', block: 'nearest' });
  }
  const slug = snap.previewSlug;
  const e = `${slug}|${tab?.busy}|${tab?.id}`;
  if (e !== endSig) {
    endSig = e;
    render(endEl, html`${slug ? html`<button class="bb-btn bb-btn-ghost" type="button" aria-label="Preview" ?disabled=${tab.busy} @click=${() => run('preview.open', { slug })}>${icon('eye')}</button>` : null}<button class="bb-btn bb-btn-ghost" id="more" type="button" aria-label="More" aria-haspopup="menu" @click=${() => openMenu(() => D.getElementById('more'), moreMenu, { up: false, end: true })}>${icon('ellipsis-vertical')}</button>`);
  }
}
