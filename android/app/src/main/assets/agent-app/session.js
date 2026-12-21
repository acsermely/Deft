// The slim line under the tabs: the shown chat's name (tap for this workspace's history) and New chat / Clear.
// Home keeps one chat, so its name opens nothing and the right side clears it instead.
import { html, render } from '/_barebone/v1/dom.js';
import { confirm } from '/_barebone/v1/app.js';
import { enter, leave } from './nav.js';
import { icon, run, ago, busyMark, unreadDot } from './ui.js';
import * as store from './store.js';

const D = document;
const bar = D.getElementById('session');
const sheet = D.getElementById('sheet-sessions');
const body = D.getElementById('sessions-body');

let ctx = null;
let sig = '';

async function clearHome() {
  if (await confirm('The conversation is deleted and Home starts a clean one.', { title: 'Clear the Home chat?', ok: 'Clear', destructive: true })) run('clearHome');
}

async function deleteSession(item) {
  if (await confirm("The conversation is deleted. The app's files stay as they are.", { title: `Delete “${item.title}”?`, ok: 'Delete', destructive: true })) run('deleteSession', { id: item.id });
}

function row(item, tab) {
  const shown = item.id === tab.sessionId;
  const mark = item.busy ? busyMark() : (item.unread || (item.pending && !shown)) ? unreadDot() : null;
  return html`<div class="bb-cell ag-srow"><button class="ag-srow-main" type="button" data-shown=${shown ? 'true' : 'false'} @click=${() => { sheet.close(); if (!shown) run('selectSession', { id: item.id }); }}><span class="ag-srow-title"><span class="bb-body bb-truncate ag-srow-name">${item.title}</span>${mark}</span><span class="bb-footnote">${item.saved ? ago(item.updatedAt) : 'New chat'}</span></button>${item.saved && !item.busy ? html`<button class="bb-btn bb-btn-ghost" type="button" aria-label=${`Delete ${item.title}`} @click=${() => deleteSession(item)}>${icon('trash-2')}</button>` : null}</div>`;
}

function paintSheet() {
  if (!ctx?.tab) return;
  const tab = ctx.tab;
  render(body, html`<div class="bb-group">${tab.sessions.map((s) => row(s, tab))}</div>`);
}

export function sync(snap) {
  const tab = store.currentTab();
  ctx = { tab, snap };
  const show = !!tab && snap.signedIn && !tab.empty && tab.sessionId !== null;
  bar.hidden = !show;
  if (!show) { sig = ''; if (sheet.open) sheet.close(); return; }
  const home = store.isHome(tab);
  const enabled = home ? !tab.sessionBlank && !tab.busy : !tab.sessionBlank;
  const s = [tab.id, tab.sessionTitle, tab.unreadOther, enabled, home].join('|');
  if (s !== sig) {
    sig = s;
    render(bar, html`<button class="ag-sess-name" type="button" ?disabled=${home} aria-haspopup="dialog" @click=${() => { paintSheet(); sheet.showModal(); enter(onBack); }}><span class="bb-footnote bb-truncate">${tab.sessionTitle}</span>${home ? null : icon('chevron-down')}${tab.unreadOther ? unreadDot() : null}</button><button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" ?disabled=${!enabled} @click=${() => (home ? clearHome() : run('newChat', { tabId: tab.id }))}>${home ? 'Clear' : 'New chat'}</button>`);
  }
  if (sheet.open) paintSheet();
}

function onBack(fromBack) {
  if (fromBack && sheet.open) sheet.close();
}

export function init() {
  sheet.addEventListener('close', () => leave(onBack));
}
