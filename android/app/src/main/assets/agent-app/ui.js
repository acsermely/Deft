// Small shared pieces: icons, the call wrapper that toasts errors, and text helpers.
import { html } from '/_barebone/v1/dom.js';
import { toast } from '/_barebone/v1/app.js';
import { request } from './client.js';

export const icon = (name) => html`<bb-icon name=${name} aria-hidden="true"></bb-icon>`;

/** Runs a host call. Resolves with the result; on failure toasts the host's message and resolves undefined. */
export async function run(method, params = {}) {
  try {
    return await request(method, params);
  } catch (e) {
    toast(e.message || 'That did not work', { tone: 'error' });
    return undefined;
  }
}

export const cap = (s) => (s ? s.charAt(0).toUpperCase() + s.slice(1) : s);

const rtf = typeof Intl !== 'undefined' && Intl.RelativeTimeFormat ? new Intl.RelativeTimeFormat([], { numeric: 'auto', style: 'short' }) : null;
/** "Just now", "5 min. ago", "yesterday". */
export function ago(time) {
  const diff = Date.now() - time;
  if (diff < 60000) return 'Just now';
  if (!rtf) return new Date(time).toLocaleString();
  const mins = Math.floor(diff / 60000);
  if (mins < 60) return rtf.format(-mins, 'minute');
  const hours = Math.floor(mins / 60);
  if (hours < 24) return rtf.format(-hours, 'hour');
  return rtf.format(-Math.floor(hours / 24), 'day');
}

export const num = (n) => Math.round(n).toLocaleString('en-US');

/** Writes text to the clipboard through the host (the page itself has no clipboard permission in a WebView). */
export async function copyText(text) {
  const ok = await run('copy', { text });
  if (ok !== undefined) toast('Copied');
}

/** The busy marker: a small shimmering bar, the runtime's only motion that needs no keyframes of ours. */
export const busyMark = () => html`<span class="bb-skeleton ag-busy" role="status" aria-label="Working"></span>`;
export const unreadDot = () => html`<span class="bb-badge ag-dot" aria-label="Needs you"></span>`;
