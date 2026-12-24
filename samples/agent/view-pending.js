// The cards that wait for the user above the composer: a file change to approve or deny (with a diff for write and
// edit), a web address the user did not name, or a button for the actions that need a real tap (granting a folder, copying text).
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { call } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { answer } from './run.js?v=39';
import { runOf } from './runs.js?v=39';
import { state, current } from './state.js?v=39';
import { copy } from './clip.js?v=39';

const el = document.getElementById('pending');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
const TITLES = { write: 'Write a file', edit: 'Edit a file', append: 'Add to a file', mkdir: 'Create a folder', move: 'Move', copy: 'Copy', rename: 'Rename', delete: 'Delete' };

async function pickFolder(card) {
  try {
    await call('files.pickTree');
    const v = await call('files.listVolumes');
    answer(card, `The user granted a folder. Places now:\n${v.map((p) => `${p.name}: ${p.path}`).join('\n')}`);
  } catch (e) {
    toast(e.message || 'Could not pick a folder', { tone: 'error' });
    if (e.code === 'cancelled') answer(card, null);
  }
}

async function doCopy(card) {
  if (await copy(card.args.text || '')) answer(card, 'The user copied the text to the clipboard.');
}

const diffRow = (r) => html`<span class="ag-drow" data-k=${r.k === '…' ? 'gap' : r.k}>${r.k === '…' ? `… ${r.t}` : `${r.k} ${r.t}`}</span>`;

function writeCard(card) {
  const p = card.preview;
  const danger = card.tool === 'delete';
  return html`<div class="bb-card ag-change">
    <h2 class="bb-headline">${TITLES[card.tool] || card.tool}</h2>
    ${repeat(p.paths, (x) => x, (x) => html`<p class="bb-footnote bb-mono ag-wrap">${x}</p>`)}
    ${p.note ? html`<p class="bb-footnote">${p.note}</p>` : null}
    ${p.rows ? html`<pre class="bb-mono ag-diff" tabindex="0" aria-label="Changes">${repeat(p.rows, (_, i) => i, diffRow)}</pre>` : null}
    <div class="ag-pend-actions ag-halves">
      <button class="bb-btn" type="button" data-tone=${danger ? 'destructive' : null} @click=${() => answer(card, false)}>Deny</button>
      <button class="bb-btn" type="button" data-primary @click=${() => answer(card, true)}>Approve</button>
    </div>
    ${state.settings.askFirst ? html`<button class="bb-btn bb-btn-ghost" type="button" @click=${() => answer(card, true, true)}>Approve and stop asking</button>` : null}
  </div>`;
}

function siteCard(card) {
  return html`<div class="bb-card ag-change">
    <h2 class="bb-headline">Open ${card.site}?</h2>
    <p class="bb-footnote">You did not mention this site. Its owner sees the whole address:</p>
    <p class="bb-footnote bb-mono ag-wrap ag-address" tabindex="0">${String(card.args.url)}</p>
    <div class="ag-pend-actions ag-halves">
      <button class="bb-btn" type="button" @click=${() => answer(card, false)}>Deny</button>
      <button class="bb-btn" type="button" data-primary @click=${() => answer(card, 'once')}>Open once</button>
    </div>
    <button class="bb-btn bb-btn-ghost" type="button" @click=${() => answer(card, 'chat')}>Always open this site in this chat</button>
  </div>`;
}

function questionCard(card) {
  const a = card.args || {};
  const options = (Array.isArray(a.options) ? a.options : []).map(String).filter(Boolean).slice(0, 8);
  return html`<div class="bb-card ag-change">
    <h2 class="bb-headline">${String(a.header || 'The agent asks').slice(0, 80)}</h2>
    <p class="bb-body ag-wrap">${String(a.prompt || '').slice(0, 600)}</p>
    <div class="ag-pend-actions">
      ${repeat(options, (o) => o, (o) => html`<button class="bb-btn" type="button" @click=${() => answer(card, `The user chose: ${o}`)}>${o}</button>`)}
      <button class="bb-btn bb-btn-ghost" type="button" @click=${() => answer(card, null)}>Skip</button>
    </div>
  </div>`;
}

function askCard(card) {
  if (card.tool === 'question') return questionCard(card);
  const folder = card.tool === 'pick_folder';
  return html`<div class="bb-card ag-change">
    <h2 class="bb-headline">${folder ? 'The agent asks for a folder' : 'Copy to the clipboard'}</h2>
    <p class="bb-footnote ag-wrap">${folder ? 'Choose a folder it may read and change.' : (card.args.text || '').slice(0, 300)}</p>
    <div class="ag-pend-actions ag-halves">
      <button class="bb-btn" type="button" @click=${() => answer(card, null)}>Skip</button>
      <button class="bb-btn" type="button" data-primary @click=${() => (folder ? pickFolder(card) : doCopy(card))}>${icon(folder ? 'folder' : 'copy')}${folder ? 'Choose folder' : 'Copy'}</button>
    </div>
  </div>`;
}

/** Shows the first waiting card of the shown chat; returns true when there is one (the composer hides then). */
let shown = null;
export function sync() {
  const card = runOf(current())?.cards[0] || null;
  el.hidden = !card;
  if (card !== shown) {
    shown = card;
    render(el, card ? (card.kind === 'write' ? writeCard(card) : card.kind === 'site' ? siteCard(card) : askCard(card)) : html``);
  }
  return !!card;
}
