// app_look's part in the check frame (sandbox.js drives it). When the Agent asks, it runs the steps in the app's page with
// the events a finger or a keyboard makes, then sends back what the steps did, the controls and headings with their places,
// the visible text and a picture of the screen. probe.js is the other half: it reports errors and answers the checks.
// Nothing here trusts what the app shows: every label and text goes back as data, and the Agent's parser checks the sizes.
(() => {
  const cfg = self.__draft || {};
  if (!cfg.check) return;

  const FINGER = 77; // the id of the pointer the steps make
  const LAYOUT_MAX = 60;
  const TEXT_MAX = 2000;
  const DRAG_STEPS = 10;
  const DRAG_GAP_MS = 16;
  const STEP_GAP_MS = 120;
  const SHOT_MAX_BYTES = 400 * 1024;
  const SHOT_MS = 10000;
  const IMAGE_MS = 2000;
  // Characters XML 1.0 does not allow: a picture of the page is an XML document, and one of these would stop it.
  const BAD_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g;
  const XHTML = 'http://www.w3.org/1999/xhtml';
  // Never copied into a picture: they add nothing to what is seen.
  const SKIP = new Set(['script', 'noscript', 'link', 'style', 'template', 'meta', 'title', 'head']);

  const say = (m) => { if (window.parent !== window) window.parent.postMessage({ draft: true, ...m }, cfg.agent); };
  const sleep = (ms) => new Promise((resolve) => { setTimeout(resolve, ms); });
  const clip = (s, n) => String(s ?? '').slice(0, n);
  const within = (p, ms, why) => Promise.race([p, new Promise((_, reject) => { setTimeout(() => reject(new Error(why)), ms); })]);

  // The frame is not on screen, so the browser barely moves its animations: a sheet that slides in would stay outside.
  // The ones with an end are taken to it; endless ones (a spinner) are left.
  function finishMotion() {
    for (let i = 0; i < 3; i++) {
      for (const a of document.getAnimations()) { try { if (Number.isFinite(a.effect?.getComputedTiming().endTime)) a.finish(); } catch (e) { /* no end */ } }
    }
  }

  /** Waits until the page has changed nothing for 300 ms, at most 3 s, then ends the motion it started. */
  async function settle() {
    let last = performance.now();
    const watch = new MutationObserver(() => { last = performance.now(); });
    watch.observe(document, { subtree: true, childList: true, attributes: true, characterData: true });
    const t0 = performance.now();
    await sleep(300);
    while (performance.now() - last < 300 && performance.now() - t0 < 3000) await sleep(50);
    watch.disconnect();
    finishMotion();
  }

  const describe = (el) => {
    const cls = typeof el.className === 'string' ? el.className.trim().split(/\s+/)[0] : '';
    return `${el.localName}${el.id ? `#${el.id}` : cls ? `.${cls}` : ''}`;
  };
  const text = (el) => (el.innerText || el.value || el.getAttribute('aria-label') || el.alt || el.placeholder || '').trim().replace(/\s+/g, ' ').slice(0, 40);
  // Ancestor or descendant, across shadow roots: an element that sits on another one is not covered by it.
  const related = (a, b) => {
    for (let n = b; n; n = n.parentNode || n.host) if (n === a) return true;
    for (let n = a; n; n = n.parentNode || n.host) if (n === b) return true;
    return false;
  };

  /** What a finger does: pointer events of type touch, then the mouse events and the click a tap makes after them. */
  // A made-up pointer cannot be captured (the browser throws), and its moves go to the element it started on anyway.
  for (const name of ['setPointerCapture', 'releasePointerCapture']) {
    const real = Element.prototype[name];
    Element.prototype[name] = function capture(id) { if (id !== FINGER) real.call(this, id); };
  }
  function touch(target, type, x, y) {
    const t = new Touch({ identifier: FINGER, target, clientX: x, clientY: y, pageX: x + scrollX, pageY: y + scrollY });
    const now = type === 'touchend' ? [] : [t];
    target.dispatchEvent(new TouchEvent(type, { bubbles: true, cancelable: true, composed: true, touches: now, targetTouches: now, changedTouches: [t] }));
  }
  const TOUCH = { pointerdown: 'touchstart', pointermove: 'touchmove', pointerup: 'touchend' };
  function pointer(target, type, x, y, buttons) {
    target.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, composed: true, clientX: x, clientY: y, pointerId: FINGER, pointerType: 'touch', isPrimary: true, button: 0, buttons }));
    if (typeof TouchEvent !== 'undefined') touch(target, TOUCH[type], x, y);
  }
  const mouse = (target, type, x, y, buttons) => {
    target.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, composed: true, clientX: x, clientY: y, button: 0, buttons }));
  };

  /** Taps the point (x, y) as a finger would: on whatever is there. `want` is the element the step named, if any. */
  async function tapAt(x, y, want, hold = 0) {
    const target = document.elementFromPoint(x, y);
    if (!target) return { note: `tap ${x},${y}: nothing is there` };
    pointer(target, 'pointerdown', x, y, 1);
    if (hold) await sleep(hold);
    pointer(target, 'pointerup', x, y, 0);
    mouse(target, 'mousedown', x, y, 1);
    mouse(target, 'mouseup', x, y, 0);
    target.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, composed: true, clientX: x, clientY: y, button: 0 }));
    const missed = want && !related(want, target) ? `, not the element the step named (${describe(want)})` : '';
    return { note: `${hold ? `held for ${hold} ms` : 'tapped'} ${describe(target)} "${text(target)}" at ${x},${y}${missed}` };
  }

  // The field or button a key goes to: the focused one, else the last one typed into.
  let typed = null;
  const keyTarget = () => {
    const active = document.activeElement;
    if (active && active !== document.body && active !== document.documentElement) return active;
    return typed?.isConnected ? typed : document.body;
  };

  async function drag(x1, y1, x2, y2) {
    const target = document.elementFromPoint(x1, y1);
    if (!target) return { note: `drag from ${x1},${y1}: nothing is there` };
    pointer(target, 'pointerdown', x1, y1, 1);
    for (let i = 1; i <= DRAG_STEPS; i++) {
      const t = i / DRAG_STEPS;
      pointer(target, 'pointermove', x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, 1);
      await sleep(DRAG_GAP_MS);
    }
    pointer(target, 'pointerup', x2, y2, 0);
    return { note: `dragged ${describe(target)} from ${x1},${y1} to ${x2},${y2}` };
  }

  async function press(key, hold) {
    const target = keyTarget();
    const init = { key, code: key === ' ' ? 'Space' : key.length === 1 ? `Key${key.toUpperCase()}` : key, bubbles: true, cancelable: true, composed: true };
    target.dispatchEvent(new KeyboardEvent('keydown', init));
    await sleep(hold || 0);
    target.dispatchEvent(new KeyboardEvent('keyup', init));
    // A button or a link takes Enter and Space as a click, as a keyboard does.
    if ((key === 'Enter' || key === ' ' || key === 'Space') && target.matches?.('button,a[href],summary,input[type=button],input[type=submit]')) target.click();
    return { note: `pressed ${key}${hold ? ` for ${hold} ms` : ''} on ${describe(target)}` };
  }

  // Sets the value as typing does (the native setter, then input), so frameworks that watch the value see each key.
  async function typeInto(selector, value) {
    const el = document.querySelector(selector);
    if (!el) return { stop: `no element matches "${selector}"` };
    const field = el.matches('input,textarea');
    if (!field && !el.isContentEditable) return { stop: `"${selector}" is not a text field` };
    typed = el;
    el.focus();
    const proto = el.localName === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const setValue = field ? Object.getOwnPropertyDescriptor(proto, 'value').set : null;
    for (const ch of value) {
      el.dispatchEvent(new KeyboardEvent('keydown', { key: ch, bubbles: true, cancelable: true, composed: true }));
      if (setValue) setValue.call(el, el.value + ch); else el.append(ch);
      el.dispatchEvent(new InputEvent('input', { data: ch, inputType: 'insertText', bubbles: true, composed: true }));
      el.dispatchEvent(new KeyboardEvent('keyup', { key: ch, bubbles: true, cancelable: true, composed: true }));
    }
    return { note: `typed ${value.length} character${value.length === 1 ? '' : 's'} into ${describe(el)}` };
  }

  /** One step: { note } when it ran, { stop } when the steps must end here. */
  async function step(s) {
    if ('tap' in s) {
      if (Array.isArray(s.tap)) return tapAt(s.tap[0], s.tap[1], null, s.hold);
      let el;
      try { el = document.querySelector(s.tap); } catch (e) { return { stop: `"${s.tap}" is not a valid CSS selector` }; }
      if (!el) return { stop: `no element matches "${s.tap}"` };
      const box = el.getBoundingClientRect();
      if (!box.width || !box.height) return { stop: `"${s.tap}" has no size on screen` };
      return tapAt(Math.round(box.left + box.width / 2), Math.round(box.top + box.height / 2), el, s.hold);
    }
    if ('drag' in s) return drag(s.drag[0], s.drag[1], s.drag[2], s.drag[3]);
    if ('press' in s) return press(s.press, s.hold);
    if ('type' in s) return typeInto(s.into, s.type);
    await sleep(s.wait);
    return { note: `waited ${s.wait} ms` };
  }

  async function runSteps(steps) {
    const notes = [];
    for (let i = 0; i < steps.length; i++) {
      const r = await step(steps[i]).catch((e) => ({ stop: clip(e?.message || e, 200) }));
      if (r.stop) return { notes, stop: { step: i + 1, why: r.stop } };
      notes.push(`${i + 1}. ${r.note}`);
      await sleep(STEP_GAP_MS);
      finishMotion(); // the next step may tap something that slides in
    }
    return { notes, stop: null };
  }

  // The controls, headings and dialogs on the screen, in page order, with what is wrong with each one's place.
  const SHOWN = 'button,a[href],input,select,textarea,summary,canvas,video,dialog,img,h1,h2,h3,[role=button],[role=link],[role=tab],[role=switch],[role=checkbox],[role=menuitem],[role=option],[role=dialog],[role=alert]';
  function layout() {
    const vw = innerWidth;
    const vh = innerHeight;
    const list = [];
    let total = 0;
    for (const el of document.querySelectorAll(SHOWN)) {
      const r = el.getBoundingClientRect();
      const cs = getComputedStyle(el);
      if (!r.width || !r.height || cs.display === 'none' || cs.visibility === 'hidden') continue;
      total++;
      if (list.length >= LAYOUT_MAX) continue;
      const cx = r.left + r.width / 2;
      const cy = r.top + r.height / 2;
      const off = cx < 0 || cy < 0 || cx > vw || cy > vh;
      const top = off ? null : document.elementFromPoint(cx, cy);
      const covered = top && !related(el, top) ? describe(top) : '';
      list.push({ tag: describe(el), label: text(el), x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height), off, covered });
    }
    return { list, total };
  }

  // The picture. The page is copied into a tree that loads nothing (a picture cannot): each element gets its computed
  // style as inline style, the style rules go along, canvases and video frames become pictures, same-origin images data
  // URLs, form values, checked boxes, scroll positions and open shadow roots go along. Then it is drawn through an SVG.
  const readUrl = (blob) => new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result);
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(blob);
  });
  // Custom properties are not in the computed list, so the ones set on the element itself are added (own).
  const own = (el) => { let out = ''; for (const p of el.style || []) if (p.startsWith('--')) out += `${p}:${el.style.getPropertyValue(p)};`; return out; };
  // Two things a ::before or placeholder inherits differently from what the computed list says: the text's fill colour is
  // listed even when it only follows `color`, and a line height that is a plain number is listed in pixels.
  const inline = (cs, src) => {
    let out = '';
    for (let i = 0; i < cs.length; i++) {
      const p = cs[i];
      const v = cs.getPropertyValue(p);
      if (v && !(/^-webkit-text-(fill|stroke)-color$/.test(p) && v === cs.color)) out += `${p}:${v};`;
    }
    const line = src?.computedStyleMap?.().get('line-height');
    return line?.unit === 'number' ? `${out}line-height:${line.value};` : out;
  };
  const pixels = (c) => { try { return c.width && c.height ? c.toDataURL('image/png') : ''; } catch (e) { return ''; } };
  function frameOf(v) {
    if (!v.videoWidth) return '';
    const c = document.createElement('canvas');
    c.width = v.videoWidth;
    c.height = v.videoHeight;
    try { c.getContext('2d').drawImage(v, 0, 0); return c.toDataURL('image/png'); } catch (e) { return ''; }
  }
  // A loaded image is drawn as it is (this also covers blob: addresses); otherwise it is fetched, and a failure leaves a gap.
  async function imageUrl(img) {
    if (img.complete && img.naturalWidth) {
      try {
        const c = document.createElement('canvas');
        c.width = img.naturalWidth;
        c.height = img.naturalHeight;
        c.getContext('2d').drawImage(img, 0, 0);
        return c.toDataURL('image/png');
      } catch (e) { /* tainted: fetch it instead */ }
    }
    const url = img.currentSrc || img.src;
    if (!url || url.startsWith('data:')) return url || '';
    const ac = new AbortController();
    const timer = setTimeout(() => ac.abort(), IMAGE_MS);
    try {
      const res = await fetch(url, { signal: ac.signal, credentials: 'omit' });
      return res.ok ? await readUrl(await res.blob()) : '';
    } catch (e) { return ''; } finally { clearTimeout(timer); }
  }

  // A picture loads nothing from the network, so what a style or a font points at goes in as a data URL (kept for the next one).
  const fetched = new Map();
  function dataUrl(url) {
    if (!fetched.has(url)) {
      fetched.set(url, (async () => {
        const ac = new AbortController();
        const timer = setTimeout(() => ac.abort(), IMAGE_MS);
        try {
          const res = await fetch(url, { signal: ac.signal, credentials: 'omit' });
          return res.ok ? await readUrl(await res.blob()) : '';
        } catch (e) { return ''; } finally { clearTimeout(timer); }
      })());
    }
    return fetched.get(url);
  }
  const URLS = /url\((["']?)(?!data:|#)([^"')]+)\1\)/g;
  async function withData(css, base = document.baseURI) {
    let out = css;
    for (const [whole, , url] of css.matchAll(URLS)) {
      let full;
      try { full = new URL(url, base).href; } catch (e) { continue; }
      if (full.startsWith(`${location.href.split('#')[0]}#`)) continue; // a shape inside this page
      out = out.replaceAll(whole, `url("${await dataUrl(full)}")`);
    }
    return out;
  }

  /**
   * The page's own style rules. Each element's look is copied inline, but the parts that are not elements (::before, a
   * slider's track, placeholder text) can only be styled by rules, and text needs its web fonts to have the right width.
   * Fonts the page never loaded are left out.
   */
  async function rules() {
    const used = new Set([...document.fonts].filter((f) => f.status === 'loaded').map((f) => f.family.replace(/["']/g, '').toLowerCase()));
    const out = [];
    const walk = (sheet, base) => {
      let list;
      try { list = sheet.cssRules; } catch (e) { return; } // a stylesheet of another site
      for (const r of list) {
        if (r instanceof CSSFontFaceRule) { if (used.has(r.style.getPropertyValue('font-family').replace(/["']/g, '').toLowerCase())) out.push([r.cssText, base]); }
        else if (r instanceof CSSImportRule) { if (r.styleSheet) walk(r.styleSheet, r.styleSheet.href || base); }
        else out.push([r.cssText, base]);
      }
    };
    for (const sheet of [...document.styleSheets, ...document.adoptedStyleSheets]) if (!sheet.disabled) walk(sheet, sheet.href || document.baseURI);
    const css = await Promise.all(out.map(([text, base]) => withData(text, base)));
    return `${css.join('\n')}\n*,*::before,*::after{animation:none!important;transition:none!important}`;
  }

  // Copies are made in a document of their own: in the page, a copied custom element (bb-icon) would run and draw itself again.
  const inert = document.implementation.createHTMLDocument('');

  // An icon can point into a drawing in another file (<use href="icons.svg#star">), which a picture cannot load: the
  // drawing itself is put in its place.
  const drawings = new Map();
  async function drawingOf(use) {
    const href = use.getAttribute('href') || use.getAttribute('xlink:href') || '';
    const url = new URL(href, document.baseURI);
    const id = decodeURIComponent(url.hash.slice(1));
    url.hash = '';
    if (!id || url.href === location.href.split('#')[0]) return null;
    if (!drawings.has(url.href)) {
      // As a parsed document from the start: the app's content policy refuses to parse a string.
      drawings.set(url.href, new Promise((resolve) => {
        const x = new XMLHttpRequest();
        x.open('GET', url);
        x.responseType = 'document';
        x.overrideMimeType('image/svg+xml');
        x.timeout = IMAGE_MS;
        x.onload = () => resolve(x.status === 200 ? x.response : null);
        x.onerror = () => resolve(null);
        x.ontimeout = () => resolve(null);
        x.send();
      }));
    }
    const found = (await drawings.get(url.href))?.getElementById(id);
    if (!found) return null;
    const box = inert.createElementNS(found.namespaceURI, 'svg');
    if (found.hasAttribute('viewBox')) box.setAttribute('viewBox', found.getAttribute('viewBox'));
    // A symbol's own colours and line style apply to everything in it.
    if (found.localName === 'symbol') for (const a of found.attributes) if (/^(fill|stroke|color|opacity)/.test(a.name)) box.setAttribute(a.name, a.value);
    for (const k of ['x', 'y']) if (use.hasAttribute(k)) box.setAttribute(k, use.getAttribute(k));
    box.style.cssText = `${found.localName === 'symbol' ? found.getAttribute('style') || '' : ''};width:${use.getAttribute('width') || '100%'};height:${use.getAttribute('height') || '100%'};`;
    box.append(...[...(found.localName === 'symbol' ? found.childNodes : [found])].map(redraw).filter(Boolean));
    return box;
  }
  // A copy of a drawing's part. Its style goes through the style object, for the same reason as in dress().
  function redraw(n) {
    if (n.nodeType === Node.TEXT_NODE) return inert.createTextNode(n.data);
    if (n.nodeType !== Node.ELEMENT_NODE || SKIP.has(n.localName)) return null;
    const el = inert.createElementNS(n.namespaceURI, n.localName);
    for (const a of n.attributes) if (a.name !== 'style' && !a.name.startsWith('on') && !a.name.startsWith('xmlns')) el.setAttribute(a.name, a.value);
    if (n.hasAttribute('style')) el.style.cssText = n.getAttribute('style');
    el.append(...[...n.childNodes].map(redraw).filter(Boolean));
    return el;
  }

  // Set through the style object: a style attribute written by script is refused by the app's content policy, and the
  // refusal would be reported as a fault of the app.
  async function dress(dst, cs, more = '', src = null) {
    dst.style.cssText = `${await withData(inline(cs, src))}${more}`;
  }

  // What is in the top layer (an open dialog or popover) is drawn over everything else, so it is copied last.
  let onTop = [];
  const inTopLayer = (el) => { try { return el.matches(':modal,:popover-open'); } catch (e) { return false; } };
  async function lift(src, dst) {
    const back = inert.createElementNS(XHTML, 'div');
    const cs = getComputedStyle(src, '::backdrop');
    await dress(back, cs, 'position:fixed;inset:0;width:auto;height:auto;display:block;');
    back.style.zIndex = '2147483646';
    dst.style.zIndex = '2147483647';
    onTop.push(back, dst);
  }

  // Text that takes one line in the app stays on one line in the picture, where widths can differ by part of a pixel.
  function oneLine(src) {
    const texts = [...src.childNodes].filter((n) => n.nodeType === Node.TEXT_NODE && n.data.trim());
    if (!texts.length) return false;
    const range = document.createRange();
    const tops = texts.flatMap((n) => { range.selectNodeContents(n); return [...range.getClientRects()].map((r) => Math.round(r.top)); });
    return tops.length > 0 && Math.max(...tops) - Math.min(...tops) < 2;
  }

  async function copyNode(src) {
    if (src.nodeType === Node.TEXT_NODE) return inert.createTextNode(clip(src.data, 100000).replace(BAD_CHARS, ''));
    if (src.nodeType !== Node.ELEMENT_NODE) return null;
    const tag = src.localName;
    if (SKIP.has(tag)) return null;
    const cs = getComputedStyle(src);
    if (cs.display === 'none') return null;
    if (tag === 'use') { const drawn = await drawingOf(src).catch(() => null); if (drawn) return drawn; }
    const picture = tag === 'canvas' || tag === 'video';
    const dst = picture ? inert.createElementNS(XHTML, 'img') : inert.createElementNS(src.namespaceURI, tag);
    for (const a of src.attributes) {
      if (a.name.startsWith('on') || a.name === 'srcset' || a.name === 'style') continue;
      try { dst.setAttribute(a.name, a.value.replace(BAD_CHARS, '')); } catch (e) { /* a name the picture cannot take */ }
    }
    if (picture) { const url = tag === 'canvas' ? pixels(src) : frameOf(src); if (url) dst.setAttribute('src', url); }
    else if (tag === 'img') { const url = await imageUrl(src); if (url) dst.setAttribute('src', url); else dst.removeAttribute('src'); }
    else if (tag === 'input') { dst.setAttribute('value', src.value); dst.removeAttribute('checked'); if (src.checked) dst.setAttribute('checked', ''); }
    else if (tag === 'textarea') dst.textContent = src.value;
    else if (tag === 'option') { if (src.selected) dst.setAttribute('selected', ''); }
    const scrolled = src !== document.documentElement && (src.scrollTop || src.scrollLeft);
    await dress(dst, cs, `${own(src)}${scrolled ? 'overflow:hidden;' : ''}${oneLine(src) ? 'white-space-collapse:collapse;text-wrap-mode:nowrap;' : ''}`, src);
    // An element with a shadow root shows the shadow tree; its slots show what is slotted into them.
    const from = src.shadowRoot ? src.shadowRoot.childNodes : (picture || tag === 'input' || tag === 'textarea') ? [] : src.childNodes;
    const kids = [];
    for (const k of from) {
      if (k.nodeType === Node.ELEMENT_NODE && k.localName === 'slot') {
        const assigned = k.assignedNodes({ flatten: true });
        for (const n of assigned.length ? assigned : k.childNodes) kids.push(await copyNode(n));
      } else kids.push(await copyNode(k));
    }
    if (scrolled) {
      const inner = inert.createElementNS(XHTML, 'div');
      inner.style.transform = `translate(${-src.scrollLeft}px,${-src.scrollTop}px)`;
      inner.append(...kids.filter(Boolean));
      dst.append(inner);
    } else dst.append(...kids.filter(Boolean));
    if (inTopLayer(src)) { await lift(src, dst); return null; }
    return dst;
  }

  async function toJpeg(canvas) {
    let blob = null;
    for (const quality of [0.8, 0.6, 0.45, 0.3]) {
      blob = await new Promise((resolve) => { canvas.toBlob(resolve, 'image/jpeg', quality); });
      if (!blob) throw new Error('the browser would not encode the picture');
      if (blob.size <= SHOT_MAX_BYTES) break;
    }
    return readUrl(blob);
  }

  async function picture(width, height) {
    onTop = [];
    const [css, root] = await Promise.all([rules(), copyNode(document.documentElement)]);
    root.append(...onTop);
    // The values the theme's variables have in the page, for the rules that use them.
    const here = getComputedStyle(document.documentElement);
    for (const name of new Set(css.match(/--[\w-]+(?=\s*:)/g))) { const v = here.getPropertyValue(name); if (v) root.style.setProperty(name, v); }
    const xml = new XMLSerializer();
    // The outer element stands in for the page's root: rules on :root[data-theme] and the like must match it.
    const attrs = [...document.documentElement.attributes].filter((a) => /^(class|lang|dir|data-[\w-]+)$/.test(a.name)).map((a) => ` ${a.name}="${a.value.replace(BAD_CHARS, '').replace(/[&<"]/g, (c) => `&#${c.charCodeAt(0)};`)}"`).join('');
    const { scrollLeft: sx, scrollTop: sy } = document.documentElement; // a page that scrolls as a whole
    const svg = `<svg xmlns="http://www.w3.org/2000/svg"${attrs} style="font-size:${here.fontSize}" width="${width}" height="${height}"><style>${css.replace(/[<&]/g, (c) => (c === '<' ? '&lt;' : '&amp;'))}</style><foreignObject x="${-sx}" y="${-sy}" width="${width + sx}" height="${height + sy}">${xml.serializeToString(root)}</foreignObject></svg>`;
    const img = new Image();
    img.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
    await img.decode();
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, width, height);
    ctx.drawImage(img, 0, 0);
    return toJpeg(canvas);
  }

  // Why a picture failed, in words the Agent can pass on.
  const whyNot = (e) => {
    const m = String(e?.message || e);
    if (/taint|secur|cross-origin/i.test(m) || e?.name === 'SecurityError') return 'the page draws something the browser will not copy (a cross-origin picture or a canvas that is not clean)';
    if (/longer than/.test(m)) return m;
    return `the browser did not draw the page (${clip(m, 120)})`;
  };

  async function look({ steps, width, height }) {
    await settle();
    const ran = await runSteps(steps);
    await settle();
    const { list, total } = layout();
    const shown = document.body ? clip(document.body.innerText || '', TEXT_MAX) : '';
    let shot = null;
    let shotWhy = '';
    try { shot = await within(picture(width, height), SHOT_MS, 'the picture took longer than 10 seconds'); } catch (e) { shotWhy = whyNot(e); }
    say({ type: 'looked', steps: ran.notes, stop: ran.stop, layout: list, layoutTotal: total, text: shown, shot, shotWhy });
  }

  addEventListener('message', (e) => {
    if (e.origin !== cfg.agent || e.source !== window.parent) return;
    if (e.data?.type === 'look') {
      look(e.data).catch((x) => say({ type: 'failed', message: `look: ${clip(x?.message || x, 200)}` }));
    }
  });
})();
