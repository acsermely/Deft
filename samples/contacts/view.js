// Contacts views: the grouped list and the contact detail. Text goes in as template values only.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { initials, sections } from './names.js';

function contactRow(c, onOpen) {
  const sub = (c.phones && c.phones[0]) || (c.emails && c.emails[0]) || c.org || '';
  return html`<button type="button" class="bb-cell" data-bb-press @click=${() => onOpen(c.id)}><span class="initials bb-headline">${initials(c.name)}</span><span class="bb-cell-body"><span class="bb-body bb-cell-title">${c.name || 'Unnamed'}</span><span class="bb-footnote bb-cell-sub">${sub}</span></span><bb-icon class="bb-chevron" name="chevron-right" aria-hidden="true"></bb-icon></button>`;
}
// The list: a state card, or one group per letter. Returns the template.
export function listView(s, onOpen) {
  if (!s.bridge) {
    return html`<div class="bb-empty"><bb-icon name="user" aria-hidden="true"></bb-icon><h2 class="bb-title3">Open in Barebone</h2><p class="bb-subhead">Contacts need the launcher bridge.</p></div>`;
  }
  if (s.note) {
    return html`<div class="bb-empty"><bb-icon name="user" aria-hidden="true"></bb-icon><h2 class="bb-title3">Can't load contacts</h2><p class="bb-subhead">${s.note}</p></div>`;
  }
  if (!s.rows.length) {
    return html`<div class="bb-empty"><bb-icon name="user" aria-hidden="true"></bb-icon><h2 class="bb-title3">${s.query ? 'No matches' : 'No contacts'}</h2><p class="bb-subhead">${s.query ? 'Search for a different name or number.' : 'Tap + to add someone.'}</p></div>`;
  }
  return html`${repeat(sections(s.rows), (sec) => sec.letter, (sec) => html`<section class="bb-stack"><h2 class="bb-labelMono">${sec.letter}</h2><div class="bb-group">${repeat(sec.rows, (c) => c.id, (c) => contactRow(c, onOpen))}</div></section>`)}`;
}
function cell(label, value, actions = '') {
  return html`<div class="bb-cell"><span class="bb-cell-body"><span class="bb-footnote bb-cell-sub">${label}</span><span class="bb-body bb-cell-title">${value}</span></span>${actions}</div>`;
}
const button = (label, icon, run) => html`<button type="button" class="bb-btn bb-btn-ghost" aria-label=${label} @click=${run}><bb-icon name=${icon} aria-hidden="true"></bb-icon></button>`;
// The detail for one contact. open(url) starts the phone's own app for a tel:, sms: or mailto: link.
export function detailView(c, open) {
  const phone = (p) => cell('Phone', p, html`${button(`Message ${p}`, 'message-circle', () => open('sms:' + p))}${button(`Call ${p}`, 'phone', () => open('tel:' + p))}`);
  const email = (e) => cell('Email', e, button(`Write to ${e}`, 'mail', () => open('mailto:' + encodeURIComponent(e).replace('%40', '@'))));
  const empty = !(c.phones?.length || c.emails?.length || c.org);
  return html`<div class="bb-stack"><div class="detail-head bb-stack"><span class="initials initials-lg bb-title1">${initials(c.name)}</span></div>${empty ? html`<p class="bb-subhead">No number or address saved.</p>` : html`<div class="bb-group">${repeat([...new Set(c.phones || [])], (p) => 'p' + p, phone)}${repeat([...new Set(c.emails || [])], (e) => 'e' + e, email)}${c.org ? cell('Organization', c.org) : ''}</div>`}</div>`;
}
export function paint(id, tpl) { render(document.getElementById(id), tpl); }
