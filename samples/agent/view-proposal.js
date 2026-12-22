// The proposal bar of an app workspace: "N files changed" with Review (the diff sheet), Preview, Discard and Apply.
// A finished turn puts its changes live by itself, so this shows only what had to wait: the turn was stopped, the checks
// found errors, or the change adds a permission. Never while the agent runs: only part of its changes is staged then.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { confirm } from '/_barebone/v1/app.js';
import { state, current, emit, saveNow } from './state.js?v=23';
import { openPreview } from './view-preview.js?v=23';
import { run, markApplied } from './run.js?v=23';
import { stagedFor, applyNow, discardNow, staged, held } from './develop.js?v=23';

const D = document;
const bar = D.getElementById('proposal');
const sheet = D.getElementById('sheet-diff');
const icon = (n) => html`<bb-icon name=${n} aria-hidden="true"></bb-icon>`;
const count = (n) => `${n} file${n === 1 ? '' : 's'} changed`;
const LABEL = { added: 'New', modified: 'Edited', deleted: 'Deleted' };

function apply(slug, closeAfter) {
  const chat = current();
  applyNow(slug).then((r) => {
    if (r?.applied && chat) { markApplied(chat, r); saveNow(chat); emit(); }
    if (closeAfter) sheet.close();
  });
}

async function discard(slug) {
  if (await confirm(`Discard all staged changes to ${slug}?`, { destructive: true, ok: 'Discard' })) { sheet.close(); await discardNow(slug); }
}

const actions = (slug, closeAfter) => html`<div class="ag-pend-actions ag-thirds">
  <button class="bb-btn" type="button" data-tone="destructive" @click=${() => discard(slug)}>Discard</button>
  <button class="bb-btn" type="button" @click=${() => { openPreview(slug); }}>${icon('eye')}Preview</button>
  <button class="bb-btn" type="button" @click=${() => apply(slug, closeAfter)}>Apply</button>
</div>`;

let barSig = '';
export function sync() {
  const slug = state.ws;
  const changes = slug === 'home' || run.busy ? [] : stagedFor(slug);
  bar.hidden = !changes.length;
  const sig = `${slug}|${held.get(slug) || ''}|${changes.map((c) => c.path + c.state).join()}`;
  if (sig === barSig) return;
  barSig = sig;
  if (!changes.length) { render(bar, html``); return; }
  render(bar, html`<div class="bb-card ag-change">
    <div class="ag-prop-head"><div class="ag-grow"><h2 class="bb-headline">${count(changes.length)}</h2><p class="bb-footnote">Not live in ${slug} yet. ${held.get(slug) || ''}</p></div>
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
