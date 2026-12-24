// The attach sheet: choose a photo with the system picker, pick from the newest photos on the phone (media.read),
// or add a text file. The grid loads only when asked, because media.read works only while the app is open.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { toast } from '/_barebone/v1/app.js';
import { addPickedPhoto, addGalleryPhoto, recentPhotos } from './attach.js?v=37';

const sheet = document.getElementById('sheet-attach');
const body = document.getElementById('attach-body');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
let done = () => undefined;

const fail = (e) => { if (e.code !== 'cancelled') toast(e.message || 'Could not attach that', { tone: 'error' }); };

async function picker() {
  try { await addPickedPhoto(); sheet.close(); done(); } catch (e) { fail(e); }
}

async function gallery() {
  render(body, html`<p class="bb-subhead">Loading photos…</p>`);
  try {
    const rows = await recentPhotos();
    const pick = async (r) => { try { await addGalleryPhoto(r); sheet.close(); done(); } catch (e) { fail(e); } };
    render(body, html`<div class="ag-grid">${repeat(rows, (r) => r.id, (r) => html`<button class="ag-photo" type="button" aria-label=${r.name || 'Photo'} @click=${() => pick(r)}>${r.preview ? html`<img class="ag-thumb-lg" alt="" src=${r.preview} />` : icon('image')}</button>`)}</div>${rows.length ? null : html`<p class="bb-subhead">No photos found.</p>`}`);
  } catch (e) {
    fail(e);
    menu();
  }
}

function menu() {
  render(body, html`<div class="bb-group">
    <button class="bb-cell" type="button" data-bb-press @click=${picker}>${icon('image')}<span class="bb-cell-body"><span class="bb-body bb-cell-title">Photo</span><span class="bb-footnote bb-cell-sub">Choose with the system picker</span></span></button>
    <button class="bb-cell" type="button" data-bb-press @click=${gallery}>${icon('images')}<span class="bb-cell-body"><span class="bb-body bb-cell-title">Recent photos</span><span class="bb-footnote bb-cell-sub">The newest pictures on this phone</span></span></button>
    <button class="bb-cell" type="button" data-bb-press @click=${() => { document.getElementById('textfile').click(); sheet.close(); }}>${icon('file-text')}<span class="bb-cell-body"><span class="bb-body bb-cell-title">Text file</span><span class="bb-footnote bb-cell-sub">Its text goes into the message</span></span></button>
  </div>`);
}

export function openAttach(onDone) {
  done = onDone;
  menu();
  sheet.showModal();
}
