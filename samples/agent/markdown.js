// Markdown to DOM for the model's replies. The text is untrusted: every piece of it reaches the page through
// createTextNode or textContent, never as markup. Links are kept only when they are https URLs and are opened by the
// host (the click is handled where the transcript lives), images are shown as their text, nothing else is supported
// that could load or run something. Streaming-friendly: an unfinished code fence or emphasis renders as it stands.

import { el, inline, inlineLines } from './markdown-inline.js?v=37';

const D = document;

const FENCE = /^\s{0,3}(`{3,}|~{3,})\s*([\w+#.-]*)[^`]*$/;
const HEADING = /^\s{0,3}(#{1,6})\s+(.*?)\s*#*\s*$/;
const RULE = /^\s{0,3}([-*_])(\s*\1){2,}\s*$/;
const ITEM = /^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$/;
const QUOTE = /^\s{0,3}>\s?(.*)$/;
const TABLE_SEP = /^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$/;

function cells(row) {
  let r = row.trim();
  if (r.startsWith('|')) r = r.slice(1);
  if (r.endsWith('|') && !r.endsWith('\\|')) r = r.slice(0, -1);
  return r.split(/(?<!\\)\|/).map((x) => x.trim().replace(/\\\|/g, '|'));
}

function codeBlock(code, lang, onCopy) {
  const box = el('div', 'ag-code');
  const bar = el('div', 'ag-code-bar');
  bar.append(el('span', 'bb-labelMono ag-code-lang', lang || 'code'));
  const btn = el('button', 'bb-btn bb-btn-ghost bb-btn-sm ag-code-copy');
  btn.type = 'button';
  btn.setAttribute('aria-label', 'Copy code');
  btn.dataset.copy = '1';
  btn.append(D.createTextNode('Copy'));
  btn.addEventListener('click', () => onCopy?.(code));
  bar.append(btn);
  const pre = el('pre', 'ag-pre');
  pre.tabIndex = 0;
  pre.append(el('code', 'bb-mono', code));
  box.append(bar, pre);
  return box;
}

function listBlock(lines, startIdx) {
  // Nested lists from indentation. Returns [element, nextIndex].
  let root = null;
  const stack = [];
  let i = startIdx;
  let last = null;
  while (i < lines.length) {
    const m = ITEM.exec(lines[i]);
    if (!m) {
      // A deeper-indented line right after an item continues that item.
      if (last && /^\s{2,}\S/.test(lines[i]) && !FENCE.test(lines[i])) { last.text += '\n' + lines[i].trim(); i += 1; continue; }
      break;
    }
    const indent = m[1].replace(/\t/g, '    ').length;
    const ordered = /\d/.test(m[2]);
    if (!root) {
      root = { indent, ordered, start: ordered ? parseInt(m[2], 10) : 1, items: [] };
      stack.push(root);
    }
    while (stack.length > 1 && indent < stack[stack.length - 1].indent) stack.pop();
    let top = stack[stack.length - 1];
    if (indent > top.indent && top.items.length) {
      const sub = { indent, ordered, start: ordered ? parseInt(m[2], 10) : 1, items: [] };
      top.items[top.items.length - 1].sub.push(sub);
      stack.push(sub);
      top = sub;
    }
    last = { text: m[3], sub: [] };
    top.items.push(last);
    i += 1;
  }
  const build = (list) => {
    const ul = el(list.ordered ? 'ol' : 'ul', 'ag-list');
    if (list.ordered && list.start !== 1) ul.start = list.start;
    for (const it of list.items) {
      const li = el('li');
      let text = it.text;
      const task = /^\[( |x|X)\]\s+/.exec(text);
      if (task) {
        const box = el('input', 'bb-checkbox ag-task');
        box.type = 'checkbox';
        box.disabled = true;
        box.checked = task[1] !== ' ';
        box.setAttribute('aria-label', box.checked ? 'Done' : 'Not done');
        li.append(box);
        text = text.slice(task[0].length);
      }
      inlineLines(text, li);
      for (const s of it.sub) li.append(build(s));
      ul.append(li);
    }
    return ul;
  };
  return [build(root), i];
}

function blocks(src, onCopy) {
  const out = D.createDocumentFragment();
  const lines = src.replace(/\r\n?/g, '\n').split('\n');
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) { i += 1; continue; }
    const f = FENCE.exec(line);
    if (f) {
      const mark = f[1];
      const body = [];
      i += 1;
      while (i < lines.length && !lines[i].trim().startsWith(mark)) { body.push(lines[i]); i += 1; }
      i += 1; // the closing fence; an unfinished block (still streaming) just ends the text
      out.append(codeBlock(body.join('\n'), f[2], onCopy));
      continue;
    }
    const h = HEADING.exec(line);
    if (h) {
      const level = h[1].length;
      const e = el(level <= 2 ? 'h3' : 'h4', level === 1 ? 'bb-title3 ag-h' : level === 2 ? 'bb-headline ag-h' : 'bb-callout ag-h');
      inline(h[2], e);
      out.append(e);
      i += 1;
      continue;
    }
    if (RULE.test(line)) { out.append(el('hr', 'ag-rule')); i += 1; continue; }
    if (QUOTE.test(line)) {
      const inner = [];
      while (i < lines.length && QUOTE.test(lines[i])) { inner.push(QUOTE.exec(lines[i])[1]); i += 1; }
      const q = el('blockquote', 'ag-quote');
      q.append(blocks(inner.join('\n'), onCopy));
      out.append(q);
      continue;
    }
    if (line.includes('|') && i + 1 < lines.length && TABLE_SEP.test(lines[i + 1]) && lines[i + 1].includes('-')) {
      const head = cells(line);
      i += 2;
      const rows = [];
      while (i < lines.length && lines[i].trim() && lines[i].includes('|')) { rows.push(cells(lines[i])); i += 1; }
      const wrap = el('div', 'ag-table');
      wrap.tabIndex = 0;
      const t = el('table');
      const thead = el('thead');
      const hr = el('tr');
      head.forEach((c) => { const th = el('th'); inline(c, th); hr.append(th); });
      thead.append(hr);
      const tbody = el('tbody');
      rows.forEach((r) => {
        const tr = el('tr');
        head.forEach((_, k) => { const td = el('td'); inline(r[k] || '', td); tr.append(td); });
        tbody.append(tr);
      });
      t.append(thead, tbody);
      wrap.append(t);
      out.append(wrap);
      continue;
    }
    if (ITEM.test(line)) {
      const [list, next] = listBlock(lines, i);
      out.append(list);
      i = next;
      continue;
    }
    // Paragraph: until a blank line or the start of another block.
    const para = [];
    while (i < lines.length && lines[i].trim() && !FENCE.test(lines[i]) && !HEADING.test(lines[i]) && !RULE.test(lines[i]) && !QUOTE.test(lines[i]) && !(para.length && ITEM.test(lines[i]))) {
      para.push(lines[i]);
      i += 1;
    }
    const p = el('p', 'bb-body ag-p');
    inlineLines(para.join('\n'), p);
    out.append(p);
  }
  return out;
}

/** Renders Markdown text to a <div class="ag-md">. onCopy(code) is called by a code block's Copy button. */
export function renderMarkdown(text, onCopy) {
  const root = el('div', 'ag-md');
  root.append(blocks(String(text ?? ''), onCopy));
  return root;
}
