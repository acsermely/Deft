// Errors above the composer, and the install-refused dialog.
import { html, render } from '/_barebone/v1/dom.js';
import { enter, leave } from './nav.js';
import { icon, run } from './ui.js';
import { request } from './client.js';

const D = document;
const alerts = D.getElementById('alerts');
const dlg = D.getElementById('dlg-refused');
const text = D.getElementById('refused-text');

let sig = '';

/** The actions the host can attach to an error: what the button says, and the call it makes. */
const ACTIONS = {
  signIn: { label: 'Sign in', method: 'signIn' },
  settings: { label: 'Open settings', method: 'open.settings' },
  compact: { label: 'Compact the chat', method: 'compact' },
};

/** The shown tab's error: what went wrong, and the action the host offers (open settings, ...). */
export function syncAlerts(tab) {
  const e = tab?.error;
  const s = e ? JSON.stringify(e) + tab.id : '';
  if (s === sig) return;
  sig = s;
  if (!e) { render(alerts, null); return; }
  const act = ACTIONS[e.action] || null;
  render(alerts, html`<div class="bb-alert" data-tone="error" role="alert" aria-live="polite">${icon('circle-alert')}<div class="ag-alert-body">${e.title ? html`<p class="bb-headline ag-wrap">${e.title}</p>` : null}<p class="bb-body ag-wrap">${e.message}</p>${act ? html`<div class="bb-card-actions"><button class="bb-btn bb-btn-soft" type="button" @click=${() => run(act.method)}>${act.label}</button></div>` : null}${e.display && e.display !== e.message ? html`<p class="bb-footnote bb-mono ag-wrap" data-wrap>${e.display}</p>` : null}</div></div>`);
}

let closingByHost = false;
export function syncRefused(snap) {
  if (snap.refused) {
    text.textContent = snap.refused;
    if (!dlg.open) { dlg.showModal(); enter(onBack); }
  } else if (dlg.open) {
    closingByHost = true;
    dlg.close();
  }
}

function onBack(fromBack) {
  if (fromBack && dlg.open) dlg.close();
}

export function init() {
  dlg.addEventListener('close', () => {
    leave(onBack);
    if (closingByHost) { closingByHost = false; return; }
    request('dismissRefused').catch(() => undefined);
  });
  D.getElementById('refused-close').addEventListener('click', () => dlg.close());
}
