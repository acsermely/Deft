// The proposal bar of an app workspace: "N files changed" with Review (the diff sheet), Preview, Discard and Apply.
// Preview and Apply call the bridge straight from the click handler, because develop.preview and develop.apply need a real tap.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { confirm } from '/_barebone/v1/app.js';
import { state } from './state.js?v=17';
import { run } from './run.js?v=17';
import { stagedFor, applyNow, previewNow, discardNow, staged } from './develop.js?v=17';

const D = document;
const bar = D.getElementById('proposal');
const sheet = D.getElementById('sheet-diff');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
const count = (n) => `${n} file${n === 1 ? '' : 's'} changed`;
const LABEL = { added: 'New', modified: 'Edited', deleted: 'Deleted' };

async function discard(slug) {
  if (await confirm(`Discard all staged changes to ${slug}?`, { destructive: true, ok: 'Discard' })) { sheet.close(); await discardNow(slug); }
}

const actions = (slug, closeAfter) => html`<div class="ag-pend-actions ag-thirds">
  <button class="bb-btn" type="button" data-tone="destructive" ?disabled=${run.busy} @click=${() => discard(slug)}>Discard</button>
  <button class="bb-btn" type="button" ?disabled=${run.busy} @click=${() => { previewNow(slug); }}>${icon('eye')}Preview</button>
  <button class="bb-btn" type="button" ?disabled=${run.busy} @click=${() => { const p = applyNow(slug); if (closeAfter) p.then(() => sheet.close()); }}>Apply</button>
</div>`;

let barSig = '';
export function sync() {
  const slug = state.ws;
  const changes = slug === 'home' ? [] : stagedFor(slug);
  bar.hidden = !changes.length;
  const sig = `${slug}|${changes.map((c) => c.path + c.state).join()}|${run.busy}`;
  if (sig === barSig) return;
  barSig = sig;
  if (!changes.length) { render(bar, html``); return; }
  render(bar, html`<div class="bb-card ag-change">
    <div class="ag-prop-head"><div class="ag-grow"><h2 class="bb-headline">${count(changes.length)}</h2><p class="bb-footnote">Staged in ${slug}. Not live until you apply.</p></div>
      <button class="bb-btn bb-btn-soft" type="button" @click=${openDiff}>Review</button></div>
    ${actions(slug, false)}
  </div>`);
}

const diffRow = (t) => {
  const k = t.startsWith('@@') ? 'gap' : t.startsWith('+') ? '+' : t.startsWith('-') ? '-' : ' ';
  return html`<span class="ag-drow" data-k=${k}>${t}</span>`;
};

const change = (c) => html`<div class="bb-card ag-change">
  <div class="ag-prop-head"><p class="bb-body bb-mono ag-wrap ag-grow">${c.path}</p><span class="bb-footnote">${LABEL[c.state] || c.state} · +${c.added} −${c.removed}</span></div>
  <pre class="bb-mono ag-diff" tabindex="0" aria-label=${`Changes to ${c.path}`}>${c.diff ? repeat(String(c.diff).split('\n'), (_, i) => i, diffRow) : '(no text changes)'}</pre></div>`;

export function openDiff() {
  const slug = state.ws;
  const changes = stagedFor(slug);
  D.getElementById('diff-title').textContent = changes.length ? count(changes.length) : 'Changes';
  render(D.getElementById('diff-body'), html`<div class="bb-stack">
    ${changes.length ? repeat(changes, (c) => c.path, change) : html`<p class="bb-footnote">Nothing is staged.</p>`}
    ${staged.get(slug)?.truncated ? html`<p class="bb-footnote">More changes exist than are shown here.</p>` : null}
    ${changes.length ? actions(slug, true) : null}
  </div>`);
  sheet.showModal();
}
