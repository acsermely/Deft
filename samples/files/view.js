// Files list view: rows, plus the empty, bridge and note states. Text goes in as template values only.
import { html, render, repeat } from '/_barebone/v1/dom.js';

function sizeText(r) {
  if (r.isDir) return 'Folder';
  return r.size !== undefined && r.size !== null ? r.size + ' B' : 'File';
}
function row(r, act) {
  return html`<button type="button" class="bb-cell" data-bb-press @click=${() => (r.isDir ? act.open(r) : act.file(r))}><span class="bb-tile-icon"><bb-icon name=${r.isDir ? 'folder' : 'file'} aria-hidden="true"></bb-icon></span><span class="bb-cell-body"><span class="bb-body bb-cell-title">${r.name}</span><span class="bb-footnote bb-cell-sub">${sizeText(r)}</span></span>${r.isDir ? html`<bb-icon class="bb-chevron" name="chevron-right" aria-hidden="true"></bb-icon>` : ''}</button>`;
}
function empty(s, act) {
  if (!s.bridge) {
    return html`<div class="bb-empty"><bb-icon name="folder" aria-hidden="true"></bb-icon><h2 class="bb-title3">Open in Barebone</h2><p class="bb-subhead">Files need the launcher bridge.</p></div>`;
  }
  if (s.noteTitle) {
    return html`<div class="bb-empty"><bb-icon name="folder" aria-hidden="true"></bb-icon><h2 class="bb-title3">${s.noteTitle}</h2><p class="bb-subhead">${s.note}</p>${s.pick ? html`<button type="button" class="bb-btn" @click=${act.pick}>Pick folder</button>` : ''}</div>`;
  }
  return html`<div class="bb-empty"><bb-icon name="folder" aria-hidden="true"></bb-icon><h2 class="bb-title3">Empty folder</h2><p class="bb-subhead">Nothing here yet.</p></div>`;
}
// Paints the list (#list, rows) or the empty state (#empty). Returns true when rows were painted.
export function paintList(s, act) {
  const hasRows = s.bridge && !s.noteTitle && s.rows.length > 0;
  render(document.getElementById('empty'), hasRows ? '' : empty(s, act));
  render(document.getElementById('list'), hasRows ? html`${repeat(s.rows, (r) => r.path, (r) => row(r, act))}` : '');
  return hasRows;
}
