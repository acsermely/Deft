// What the agent waits on: a question stepper, a consent card, or a list of changes to apply. While one shows, the
// composer is hidden, as in the sheet this page replaced. Local choices (question index, picked option, typed answer)
// live here so a state push does not wipe them; the panel repaints only when its own signature changes.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { run } from './ui.js';

const panel = document.getElementById('pending');

const CONSENT_TITLE = "Share this app's data with the AI?";

let q = { key: '', index: 0, picked: [], custom: [] };
let sig = '';
let ctx = null;

const questionOf = (p) => p.question || (p.questions && p.questions[0]) || { header: '', prompt: p.preview || '', options: [] };

/** 'question' | 'consent' | 'apply' | null */
export function kindOf(tab) {
  const list = tab.pendingTools;
  if (!list.length) return null;
  if (list.some((p) => p.kind === 'QUESTION')) return 'question';
  if (list.every((p) => p.kind === 'CONSENT')) return 'consent';
  return 'apply';
}

function questionView(tab) {
  const prompts = tab.pendingTools.map(questionOf);
  const i = Math.max(0, Math.min(q.index, prompts.length - 1));
  const cur = prompts[i];
  const last = i === prompts.length - 1;
  const busy = tab.busy;
  const submit = () => {
    if (!last) { q.index = i + 1; paint(); return; }
    const answers = prompts.map((p, k) => (q.custom[k] || '').trim() || (p.options[q.picked[k]] ?? ''));
    run('answer', { answers });
  };
  return html`<div class="ag-pend-body">${prompts.length > 1 ? html`<p class="bb-caption ag-muted">${`Question ${i + 1} of ${prompts.length}`}</p>` : null}${cur.header ? html`<h2 class="bb-headline ag-wrap">${cur.header}</h2>` : null}<p class="bb-body ag-wrap">${cur.prompt}</p>${cur.options.length ? html`<div class="bb-group" role="radiogroup" aria-label=${cur.header || 'Options'}>${repeat(cur.options, (o) => o, (o, oi) => html`<label class="bb-cell"><input class="bb-checkbox ag-radio" type="radio" name="q-opt" .checked=${q.picked[i] === oi} @change=${() => { q.picked[i] = oi; }} /><span class="bb-cell-body"><span class="bb-body bb-cell-title ag-wrap">${o}</span></span></label>`)}</div>` : null}<label class="bb-subhead" for="q-custom">Custom answer (optional)</label><input class="bb-input" id="q-custom" type="text" autocomplete="off" .value=${q.custom[i] || ''} @input=${(e) => { q.custom[i] = e.target.value; }} @keydown=${(e) => { if (e.key === 'Enter') { e.preventDefault(); submit(); } }} /></div><div class="ag-pend-actions">${i > 0 ? html`<button class="bb-btn bb-btn-ghost" type="button" ?disabled=${busy} @click=${() => { q.index = i - 1; paint(); }}>Back</button>` : null}<button class="bb-btn" data-primary type="button" ?disabled=${busy} @click=${submit}>${last ? 'Submit' : 'Next'}</button><button class="bb-btn bb-btn-ghost" type="button" ?disabled=${busy} @click=${() => run('reject')}>Skip</button></div>`;
}

function consentView(tab) {
  const first = tab.pendingTools[0];
  const busy = tab.busy;
  return html`<div class="ag-pend-body"><h2 class="bb-title3">${first.consentTitle || CONSENT_TITLE}</h2><p class="bb-footnote ag-wrap ag-consent-text">${first.preview}</p></div><div class="ag-pend-actions ag-halves"><button class="bb-btn" type="button" ?disabled=${busy} @click=${() => run('consent', { allow: false })}>Don't allow</button><button class="bb-btn" data-primary type="button" ?disabled=${busy} @click=${() => run('consent', { allow: true })}>Allow</button></div>`;
}

function applyView(tab) {
  const busy = tab.busy;
  return html`<div class="ag-pend-body"><h2 class="bb-title3">Apply these changes?</h2>${repeat(tab.pendingTools, (p) => p.id, (p) => html`<article class="bb-card ag-change"><p class="bb-headline ag-wrap">${p.name}</p><pre class="bb-mono ag-diff" data-wrap tabindex="0">${p.preview}</pre></article>`)}</div><div class="ag-pend-actions"><button class="bb-btn" data-primary type="button" ?disabled=${busy} @click=${() => run('apply')}>Apply</button><button class="bb-btn bb-btn-ghost" type="button" ?disabled=${busy} @click=${() => run('reject')}>Reject</button></div>`;
}

function paint() {
  if (!ctx) return;
  const { tab } = ctx;
  const kind = kindOf(tab);
  render(panel, kind === 'question' ? questionView(tab) : kind === 'consent' ? consentView(tab) : applyView(tab));
  const body = panel.querySelector('.ag-pend-body');
  if (body) body.scrollTop = 0;
}

/** Paints the panel for `tab`; returns the kind that shows, or null (panel hidden). */
export function sync(tab) {
  ctx = { tab };
  const kind = kindOf(tab);
  panel.hidden = !kind;
  if (!kind) { sig = ''; q = { key: '', index: 0, picked: [], custom: [] }; return null; }
  const key = tab.id + tab.pendingTools.map((p) => `${p.id}${p.preview}`).join('~');
  if (key !== q.key) {
    q = { key, index: 0, picked: tab.pendingTools.map(() => 0), custom: tab.pendingTools.map(() => '') };
    sig = '';
  }
  const next = `${kind}|${key}|${tab.busy}`;
  if (next !== sig) { sig = next; paint(); }
  return kind;
}
