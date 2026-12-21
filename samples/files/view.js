// Files list view: rows, plus the empty, bridge and note states. Text goes in as template values only.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { sizeText, iconOf } from './names.js';

function row(r, act, top) {
  const main = html`<button type="button" class="file-main" data-bb-press @click=${() => (r.isDir ? act.open(r) : act.more(r))}><span class="bb-tile-icon"><bb-icon name=${iconOf(r)} aria-hidden="true"></bb-icon></span><span class="bb-cell-body"><span class="bb-body bb-cell-title">${r.name}</span><span class="bb-footnote bb-cell-sub">${r.isDir ? 'Folder' : sizeText(r.size)}</span></span></button>`;
  // The top level can be the phone's own Downloads folder, which is not the app's to rename or delete.
  return html`<div class="bb-cell file-row">${main}${top ? '' : html`<button type="button" class="bb-btn bb-btn-ghost" aria-label=${`Actions for ${r.name}`} @click=${() => act.more(r)}><bb-icon name="ellipsis" aria-hidden="true"></bb-icon></button>`}</div>`;
}
const state = (title, text, action = '') => html`<div class="bb-empty"><bb-icon name="folder" aria-hidden="true"></bb-icon><h2 class="bb-title3">${title}</h2><p class="bb-subhead">${text}</p>${action}</div>`;
function empty(s, act) {
  if (!s.bridge) return state('Open in Barebone', 'Files need the launcher bridge.');
  if (s.note) return state("Can't open this folder", s.note, html`<button type="button" class="bb-btn" @click=${act.pick}>Pick folder</button>`);
  return state('Empty folder', 'Nothing here yet.');
}
// Paints the list (#list, rows) or the empty state (#empty). Returns true when rows were painted.
export function paintList(s, act) {
  const hasRows = s.bridge && !s.note && s.rows.length > 0;
  render(document.getElementById('empty'), hasRows || s.loading ? '' : empty(s, act));
  render(document.getElementById('list'), hasRows ? html`${repeat(s.rows, (r) => r.path, (r) => row(r, act, s.top))}` : '');
  return hasRows;
}
