// web_fetch: reads an https page and returns its text. The bridge's net.fetch comes first (no CORS limits; it takes up to
// 5 MB in 30 s, and older launchers 2 MB in 15 s); plain fetch is the fallback when it is not available or fails. The
// page's text is untrusted data for the model, so it stays inside a <web_page> wrapper, also when it is cut.
import { call } from '/_barebone/v1/bridge.js';
import { TOOL_OUT, NOTE_ROOM, windowText, windowNote } from './read-page.js?v=37';

const SKIP = 'script,style,noscript,svg,template,iframe,canvas,head';
const BLOCK = 'p,div,section,article,header,footer,li,ul,ol,tr,table,h1,h2,h3,h4,h5,h6,pre,blockquote,br,main,nav,aside';
const TIMEOUT_MS = 30000;
const CACHE_MS = 5 * 60 * 1000; // a continuation (offset) reads the same copy of the page
const CACHE_PAGES = 4;
const cache = new Map(); // url -> { at, status, text }

export function htmlToText(html) {
  const doc = new DOMParser().parseFromString(html, 'text/html');
  const title = doc.title?.trim();
  doc.querySelectorAll(SKIP).forEach((n) => n.remove());
  doc.querySelectorAll(BLOCK).forEach((n) => n.append('\n'));
  doc.querySelectorAll('td,th').forEach((n) => n.append(' | '));
  const text = (doc.body?.textContent || '').replace(/[ \t\f\v]+/g, ' ').replace(/ ?\n ?/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
  return (title ? `Title: ${title}\n\n` : '') + text;
}

async function getText(url, signal) {
  try {
    const r = await call('net.fetch', { url });
    const type = Object.entries(r.headers || {}).find(([k]) => k.toLowerCase() === 'content-type')?.[1] || '';
    return { status: r.status, type: String(type), body: typeof r.body === 'string' ? r.body : '' };
  } catch (e) {
    if (e.code === 'rate_limited') throw e;
    const r = await fetch(url, { signal });
    return { status: r.status, type: r.headers.get('content-type') || '', body: await r.text() };
  }
}

// Gives up after TIMEOUT_MS: the fallback fetch is aborted, the bridge call is only left behind.
async function fetchWithTimeout(url) {
  const ac = new AbortController();
  let timer;
  const timeout = new Promise((_, reject) => {
    timer = setTimeout(() => { ac.abort(); reject(new Error(`The page did not answer within ${TIMEOUT_MS / 1000} seconds.`)); }, TIMEOUT_MS);
  });
  try { return await Promise.race([getText(url, ac.signal), timeout]); } finally { clearTimeout(timer); }
}

async function loadPage(url) {
  const hit = cache.get(url);
  if (hit && Date.now() - hit.at < CACHE_MS) return hit;
  const { status, type, body } = await fetchWithTimeout(url);
  const text = /html|xml/i.test(type) || /^\s*</.test(body) ? htmlToText(body) : body;
  const page = { at: Date.now(), status, text };
  cache.delete(url);
  cache.set(url, page);
  while (cache.size > CACHE_PAGES) cache.delete(cache.keys().next().value);
  return page;
}

export async function webFetch({ url, max_chars, offset }) {
  let u;
  try { u = new URL(url); } catch (e) { throw new Error('That is not a valid URL.'); }
  if (u.protocol !== 'https:') throw new Error('Only https URLs can be fetched.');
  const budget = Math.min(Math.max(Math.floor(Number(max_chars)) || TOOL_OUT - NOTE_ROOM, 500), TOOL_OUT - NOTE_ROOM);
  const start = Math.max(0, Math.floor(Number(offset)) || 0);
  const page = await loadPage(u.href);
  const w = windowText(page.text, start, budget);
  const note = w.more ? `\n${windowNote(w, 'Call web_fetch with the same url and this offset to continue.')}` : '';
  const body = start >= page.text.length && page.text.length ? `(offset ${start} is past the end of the page, which has ${page.text.length} characters)` : w.text;
  return `<web_page url="${u.href}" status="${page.status}">\n${body}${note}\n</web_page>`;
}
