// web_fetch: reads an https page and returns its text. The bridge's net.fetch comes first (no CORS limits, 2 MB cap);
// plain fetch is the fallback when it is not available. The page's text is untrusted data for the model.
import { call } from '/_barebone/v1/bridge.js';

const SKIP = 'script,style,noscript,svg,template,iframe,canvas,head';
const BLOCK = 'p,div,section,article,header,footer,li,ul,ol,tr,table,h1,h2,h3,h4,h5,h6,pre,blockquote,br,main,nav,aside';

export function htmlToText(html) {
  const doc = new DOMParser().parseFromString(html, 'text/html');
  const title = doc.title?.trim();
  doc.querySelectorAll(SKIP).forEach((n) => n.remove());
  doc.querySelectorAll(BLOCK).forEach((n) => n.append('\n'));
  doc.querySelectorAll('td,th').forEach((n) => n.append(' | '));
  const text = (doc.body?.textContent || '').replace(/[ \t\f\v]+/g, ' ').replace(/ ?\n ?/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
  return (title ? `Title: ${title}\n\n` : '') + text;
}

async function getText(url) {
  try {
    const r = await call('net.fetch', { url });
    const type = Object.entries(r.headers || {}).find(([k]) => k.toLowerCase() === 'content-type')?.[1] || '';
    return { status: r.status, type: String(type), body: typeof r.body === 'string' ? r.body : '' };
  } catch (e) {
    if (e.code === 'rate_limited') throw e;
    const r = await fetch(url);
    return { status: r.status, type: r.headers.get('content-type') || '', body: await r.text() };
  }
}

export async function webFetch({ url, max_chars }) {
  let u;
  try { u = new URL(url); } catch (e) { throw new Error('That is not a valid URL.'); }
  if (u.protocol !== 'https:') throw new Error('Only https URLs can be fetched.');
  const limit = Math.min(Math.max(Number(max_chars) || 12000, 500), 30000);
  const { status, type, body } = await getText(u.href);
  const text = /html|xml/i.test(type) || /^\s*</.test(body) ? htmlToText(body) : body;
  const clipped = text.length > limit ? `${text.slice(0, limit)}\n[cut: ${text.length - limit} more characters]` : text;
  return `<web_page url="${u.href}" status="${status}">\n${clipped}\n</web_page>`;
}
