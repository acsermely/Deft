// Inline Markdown (code spans, emphasis, links) to DOM nodes. See markdown.js for the safety rules: text only through
// createTextNode, links only https.
const D = document;

export function el(tag, cls, text) {
  const e = D.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined && text !== null) e.textContent = text;
  return e;
}

const HTTPS = /^https:\/\/[^\s<>"'`]+$/i;
const MAX_DEPTH = 5;

function isWord(c) { return !!c && /[\p{L}\p{N}]/u.test(c); }

function link(label, url, depth) {
  const a = el('a', 'ag-link');
  a.href = url;
  a.rel = 'noopener noreferrer';
  a.dataset.url = url;
  if (label) inline(label, a, depth + 1, true); else a.textContent = url;
  return a;
}

/** Appends the inline content of s to parent. */
export function inline(s, parent, depth = 0, noLinks = false) {
  let i = 0;
  let buf = '';
  const flush = () => { if (buf) { parent.append(D.createTextNode(buf)); buf = ''; } };
  while (i < s.length) {
    const c = s[i];
    if (c === '\\' && i + 1 < s.length && /[\\`*_{}[\]()#+\-.!~|>]/.test(s[i + 1])) { buf += s[i + 1]; i += 2; continue; }
    if (c === '`') {
      let n = 1;
      while (s[i + n] === '`') n += 1;
      const fence = '`'.repeat(n);
      const end = s.indexOf(fence, i + n);
      if (end > i + n) {
        flush();
        parent.append(el('code', 'bb-mono ag-icode', s.slice(i + n, end).replace(/^ (.*) $/, '$1')));
        i = end + n;
        continue;
      }
      buf += fence;
      i += n;
      continue;
    }
    if ((c === '!' && s[i + 1] === '[') || c === '[') {
      const start = c === '!' ? i + 1 : i;
      const close = s.indexOf(']', start + 1);
      if (close > 0 && s[close + 1] === '(') {
        const end = s.indexOf(')', close + 2);
        if (end > 0) {
          const label = s.slice(start + 1, close);
          const url = s.slice(close + 2, end).trim().split(/\s+/)[0] || '';
          flush();
          if (c !== '!' && !noLinks && depth < MAX_DEPTH && HTTPS.test(url)) parent.append(link(label, url, depth));
          else {
            // Not a safe link, or an image: the label as plain text, then the address so nothing is hidden.
            inline(label || '', parent, depth + 1, true);
            if (url) parent.append(D.createTextNode(` (${url})`));
          }
          i = end + 1;
          continue;
        }
      }
    }
    if (c === 'h' && !noLinks && (s.startsWith('https://', i)) && !isWord(s[i - 1])) {
      const m = /^https:\/\/[^\s<>"'`]+/.exec(s.slice(i));
      if (m) {
        let url = m[0];
        // Sentence punctuation after a bare address is not part of it.
        while (/[.,;:!?)\]}'"]$/.test(url)) url = url.slice(0, -1);
        if (HTTPS.test(url)) {
          flush();
          parent.append(link('', url, depth));
          i += url.length;
          continue;
        }
      }
    }
    if ((c === '*' || c === '_' || c === '~') && depth < MAX_DEPTH) {
      const two = s[i + 1] === c;
      const mark = two ? c + c : c;
      // `~` only means strike-through when doubled.
      if (c !== '~' || two) {
        const from = i + mark.length;
        const first = s[from];
        let end = -1;
        if (first && !/\s/.test(first)) {
          let at = s.indexOf(mark, from + 1);
          while (at > 0) {
            const before = s[at - 1];
            const after = s[at + mark.length];
            const sameRun = after === c; // a longer run: skip it
            if (!/\s/.test(before) && !sameRun && (c !== '_' || !isWord(after))) { end = at; break; }
            at = s.indexOf(mark, at + 1);
          }
        }
        const okOpen = c !== '_' || !isWord(s[i - 1]);
        if (end > 0 && okOpen) {
          flush();
          const node = el(c === '~' ? 'del' : two ? 'strong' : 'em');
          inline(s.slice(from, end), node, depth + 1, noLinks);
          parent.append(node);
          i = end + mark.length;
          continue;
        }
      }
    }
    buf += c;
    i += 1;
  }
  flush();
}

/** Inline content with soft line breaks kept as <br>. */
export function inlineLines(text, parent) {
  const lines = text.split('\n');
  lines.forEach((ln, k) => {
    if (k) parent.append(el('br'));
    inline(ln.replace(/\s+$/, ''), parent);
  });
}

