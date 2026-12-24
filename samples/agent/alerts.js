// The notice above the composer: why a turn stopped, with Retry when trying again can help, or a way to fix the key.
import { html, render } from '/_barebone/v1/dom.js';
import { retry } from './run.js?v=37';
import { errorOf, setError } from './runs.js?v=37';
import { emit, current, useModel } from './state.js?v=37';
import { FREE_MODEL } from './models.js?v=37';
import { openContext, openAccount } from './sheets.js?v=37';

const el = document.getElementById('alerts');
const RETRY = new Set(['network', 'rate', 'server', 'loop', 'other']);
let shown = '';

export function sync() {
  const chat = current();
  const e = errorOf(chat);
  const sig = e ? `${chat.id}${e.kind}${e.message}` : '';
  if (sig === shown) return;
  shown = sig;
  if (!e) { render(el, html``); return; }
  const note = e.kind === 'note';
  const dismiss = () => { setError(chat, null); emit(); };
  render(el, html`<div class="bb-alert" data-tone=${note ? 'info' : 'error'} role="alert"><bb-icon name="circle-alert" aria-hidden="true"></bb-icon>
    <div class="ag-alert-body"><span class="bb-body">${e.message}</span>
      <div class="bb-cluster">
        ${RETRY.has(e.kind) ? html`<button class="bb-btn bb-btn-sm" type="button" @click=${() => { dismiss(); retry(); }}>Try again</button>` : null}
        ${e.kind === 'credits' ? html`<button class="bb-btn bb-btn-sm" type="button" @click=${() => { dismiss(); useModel(FREE_MODEL); retry(); }}>Use free models</button>` : null}
        ${e.kind === 'badkey' || e.kind === 'nokey' || e.kind === 'credits' ? html`<button class="bb-btn bb-btn-sm" type="button" @click=${() => { dismiss(); openAccount(); }}>Account</button>` : null}
        ${e.kind === 'context' ? html`<button class="bb-btn bb-btn-sm" type="button" @click=${() => { dismiss(); openContext(); }}>Compact</button>` : null}
        <button class="bb-btn bb-btn-ghost bb-btn-sm" type="button" @click=${dismiss}>Dismiss</button>
      </div></div></div>`);
}
