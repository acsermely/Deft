// Shared pieces for the Settings pages: rows, groups, sections, switches, prompts and the call wrapper.
import { html, repeat } from '/_barebone/v1/dom.js';
import { confirm, prompt, toast } from '/_barebone/v1/app.js';
import { request } from './client.js';

let refreshFn = () => {};

/** The router registers its paint here; actions call refresh() once they settle. */
export const setRefresh = (fn) => { refreshFn = fn; };
export const refresh = () => refreshFn();

export const icon = (name) => html`<bb-icon name=${name} aria-hidden="true"></bb-icon>`;
const tile = (name, img) => {
  if (img) return html`<span class="bb-tile-icon"><img class="set-app" alt="" src=${img} /></span>`;
  return name ? html`<span class="bb-tile-icon">${icon(name)}</span>` : null;
};
export const cellText = (title, sub = '') => html`<span class="bb-cell-body"><span class="bb-body bb-cell-title">${title}</span>${sub ? html`<span class="bb-footnote bb-cell-sub">${sub}</span>` : null}</span>`;
const valueCell = (v) => (v ? html`<span class="bb-subhead bb-cell-value">${v}</span>` : null);
const chevron = () => html`<bb-icon class="bb-chevron" name="chevron-right" aria-hidden="true"></bb-icon>`;

// No enter stagger: settings pages appear at once, like Android's own. A staggered rise on every
// navigation read as too much motion for a screen people move through quickly.
export const group = (items) => html`<div class="bb-group">${items}</div>`;
export const section = (title, items) => html`<div class="set-section"><h2 class="bb-labelMono">${title}</h2>${items}</div>`;
export const page = (title, body) => html`<section class="bb-page" data-large-title><h1 class="bb-largeTitle">${title}</h1>${body}</section>`;
export const note = (text) => html`<p class="bb-footnote set-note">${text}</p>`;
export const notice = (tone, ico, text) => html`<div class="bb-alert" data-tone=${tone} role="status">${icon(ico)}<span class="bb-body">${text}</span></div>`;
export const empty = (ico, title, sub) => html`<div class="bb-empty">${icon(ico)}<h2 class="bb-title3">${title}</h2><p class="bb-subhead">${sub}</p></div>`;

/** A row that navigates. */
export function link({ title, sub = '', value = '', ico = '', img = '', href, key = '', ext = false }) {
  return html`<a class="bb-cell" href=${href} data-key=${key || null}>${tile(ico, img)}${cellText(title, sub)}${valueCell(value)}${ext ? icon('external-link') : chevron()}</a>`;
}
/** A row that runs an action. */
export function action({ title, sub = '', value = '', ico = '', key = '', onClick }) {
  return html`<button class="bb-cell" type="button" data-bb-press data-key=${key || null} @click=${onClick}>${tile(ico)}${cellText(title, sub)}${valueCell(value)}${chevron()}</button>`;
}
/** A row with a trailing control or nothing to tap. */
export function plain({ title, sub = '', ico = '', key = '', end = null }) {
  return html`<div class="bb-cell" data-key=${key || null}>${tile(ico)}${cellText(title, sub)}${end}</div>`;
}
export function toggle({ title, sub = '', ico = '', key = '', on, change }) {
  return html`<label class="bb-cell" data-key=${key || null}>${tile(ico)}${cellText(title, sub)}<input class="bb-switch" type="checkbox" role="switch" aria-label=${title} .checked=${!!on} @change=${(e) => change(e.target.checked)} /></label>`;
}
export function softButton(label, onClick) {
  return html`<button class="bb-btn bb-btn-soft" type="button" @click=${onClick}>${label}</button>`;
}
export function dangerButton(label, ico, onClick) {
  return html`<button class="bb-btn" data-tone="destructive" type="button" @click=${onClick}>${icon(ico)}${label}</button>`;
}
/** One choice of a small enum. options: [value, label] pairs. */
export function segmented(label, options, current, pick, key = '') {
  return html`<div class="set-pad" data-key=${key || null}><div class="bb-segmented" role="group" aria-label=${label}>${repeat(options, (o) => o[0], ([v, t]) => html`<button type="button" aria-pressed=${v === current ? 'true' : 'false'} @click=${() => pick(v)}>${t}</button>`)}</div></div>`;
}

/** Runs a call. Success toasts opts.done (or opts.go navigates); errors show the native message. Always refreshes the page unless navigating. */
export async function run(method, params = {}, opts = {}) {
  try {
    const result = await request(method, params);
    if (opts.go) { location.hash = opts.go; return result; }
    if (opts.done) toast(opts.done, { tone: 'success' });
    refresh();
    return result;
  } catch (e) {
    toast(e.message || 'That did not work', { tone: 'error' });
    refresh();
    return undefined;
  }
}

/** Runs fn after the user confirms. */
export async function sure(message, opts, fn) {
  if (await confirm(message, opts)) return fn();
  return undefined;
}

/** Asks for a whole number at least min. Returns null when cancelled or invalid. */
export async function askNumber(label, current, min = 1) {
  const v = await prompt(label, { value: String(current ?? ''), ok: 'Save' });
  if (v === null) return null;
  const n = Number(v.trim());
  if (!Number.isFinite(n) || n < min) {
    toast(`Enter a number of at least ${min}`, { tone: 'error' });
    return null;
  }
  return Math.round(n);
}

export function bytes(n) {
  if (n >= 1048576) return `${Math.round(n / 1048576)} MB`;
  if (n >= 1024) return `${Math.round(n / 1024)} KB`;
  return `${n} B`;
}
export const when = (at) => new Date(at).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' });
export const host = (origin) => (origin || '').replace(/^https?:\/\//, '');
export const cap = (s) => s.charAt(0).toUpperCase() + s.slice(1);
export const enc = encodeURIComponent;

/** The accent as a name: a preset name when it matches one, else the wallpaper or the raw value. */
export function accentName(theme) {
  const p = theme.presets.find((x) => x.name === theme.accent || x.value === theme.accent);
  if (p) return cap(p.name);
  if (theme.accent === theme.wallpaperValue) return 'Wallpaper';
  return theme.accent;
}
