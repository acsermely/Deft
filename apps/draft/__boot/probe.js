// Runs before the draft app's own scripts: reports its errors to the Agent, stands in for the phone (window.barebone),
// and answers the Agent's questions (what rendered, do the buttons do anything, do the tests pass). look.js does app_look.
(() => {
  const cfg = self.__draft || {};
  // Check frames only: a WebGL canvas keeps its picture after it is drawn, so look.js can copy it (no preserveDrawingBuffer
  // otherwise: the copy would come out empty). Set before any script of the app runs, as this file loads first.
  if (cfg.check) {
    for (const C of [HTMLCanvasElement, typeof OffscreenCanvas === 'undefined' ? null : OffscreenCanvas]) {
      if (!C) continue;
      const get = C.prototype.getContext;
      C.prototype.getContext = function getContext(type, attrs) {
        return get.call(this, type, /webgl/.test(String(type)) ? { ...(attrs || {}), preserveDrawingBuffer: true } : attrs);
      };
    }
  }
  const NOT_HERE = 'does not run in the preview';
  const clip = (v, n = 600) => String(v).slice(0, n);
  const text = (v) => { if (v instanceof Error) return v.stack || String(v); if (v && typeof v === 'object') { try { return JSON.stringify(v); } catch (e) { return String(v); } } return String(v); };
  const say = (m) => { if (window.parent !== window) window.parent.postMessage({ draft: true, ...m }, cfg.agent); };
  const local = (u) => String(u || '').replace(`${location.origin}/`, '');
  let sent = 0;
  let last = performance.now();
  const finding = (level, source, message, url, line) => {
    if (sent++ > 200) return;
    // A phone call that cannot work here is not the app's fault.
    say({ type: 'finding', level: message.includes(NOT_HERE) ? 'warn' : level, source, message: clip(message).replaceAll(`${location.origin}/`, ''), url: local(url) || undefined, line: line || undefined });
  };

  for (const [name, level] of [['error', 'error'], ['warn', 'warn']]) {
    const real = console[name];
    console[name] = (...a) => { finding(level, 'console', a.map(text).join(' ')); real.apply(console, a); };
  }
  addEventListener('error', (e) => {
    const t = e.target;
    if (t && t !== window && t.tagName) finding(t.tagName === 'IMG' ? 'warn' : 'error', 'load', `${t.tagName.toLowerCase()} did not load: ${local(t.src || t.href)}`, t.src || t.href);
    else finding('error', 'console', e.error ? text(e.error) : e.message || 'error', e.filename, e.lineno);
  }, true);
  addEventListener('unhandledrejection', (e) => finding('error', 'console', `Unhandled rejection: ${text(e.reason)}`));
  // Not for what the Agent's own files do (look.js reads an icon file whose styles the policy refuses).
  addEventListener('securitypolicyviolation', (e) => String(e.sourceFile).includes('/__boot/') || finding('error', 'csp', `${e.effectiveDirective} blocked ${e.blockedURI}`, e.sourceFile, e.lineNumber));
  navigator.serviceWorker?.addEventListener('message', (e) => { if (e.data?.missing) finding('error', 'http', `404 ${e.data.missing.slice(1)}`); });
  navigator.serviceWorker?.startMessages();
  // The app's own service worker would replace the one that serves it.
  try { navigator.serviceWorker.register = () => new Promise(() => {}); } catch (e) { /* no service workers */ }

  // The launcher's Trusted Types policies (LocalPagePolicies in CspBuilder.kt).
  try {
    let policy = trustedTypes.createPolicy('barebone', { createHTML: (s) => String(s) });
    Object.defineProperty(window, '__bareboneTT', { value: () => { const p = policy; policy = null; return p; } });
    trustedTypes.createPolicy('default', {
      createScriptURL: (u) => { try { const x = new URL(String(u), location.href); return !x.username && !x.password && (x.origin === location.origin || x.protocol === 'https:') ? String(u) : null; } catch (e) { return null; } },
    });
  } catch (e) { /* older engine */ }

  // The stand-in phone. Checks the arguments against the bridge catalog, then hands the call to the sample phone (mock.js).
  // Dialogs and real Bluetooth go to the Agent over postMessage and come back by id; the Agent answers them one at a time.
  let calls = 0;
  const methods = cfg.methods || {};
  const pending = new Map();
  let seq = 0;
  const ask = (type, body) => new Promise((resolve, reject) => {
    const id = String(++seq);
    pending.set(id, { resolve, reject });
    say({ type, id, ...body });
  });
  const answer = (d) => {
    const id = String(d.id);
    const waiting = pending.get(id);
    if (!waiting) return;
    pending.delete(id);
    if (d.type === 'chosen') return waiting.resolve(d.option);
    if (d.ok) return waiting.resolve(d.value);
    // Rejects the call with the same name and code a real launcher's error has.
    const e = d.error || {};
    const err = self.__bareboneMock.error(e.code || 'failed', e.message || 'The call failed');
    if (e.name) err.name = e.name;
    waiting.reject(err);
  };
  const mock = self.__bareboneMock({
    outcome: cfg.outcome,
    check: !!cfg.check,
    real: cfg.real || [],
    allowed: cfg.allowed || [],
    gated: cfg.gated || [],
    capabilities: cfg.capabilities,
    choose: (title, detail, options) => ask('choose', { title, detail, options }),
    callReal: (method, args) => ask('real', { method, args }),
    now: () => Date.now(),
    later: (fn, ms) => setTimeout(fn, ms),
  });
  // Every capability the build knows, with the state the app has: the manifest's own ids are granted, the rest undeclared.
  // cfg.build is the full list the Agent sends; without it the manifest's ids are the whole list.
  const capabilityStates = () => {
    const declaredIds = new Set(cfg.capabilities || []);
    const all = cfg.build || cfg.capabilities || [];
    return all.map((id) => ({ id, state: declaredIds.has(id) ? 'granted' : 'undeclared' }));
  };
  const refuse = (code, message) => Promise.reject(self.__bareboneMock.error(code, message));
  const invoke = (m, args = {}) => {
    calls++;
    const spec = Object.hasOwn(methods, m) ? methods[m] : null;
    if (!spec) return refuse('unsupported', `unknown bridge method ${m}`);
    const [takes, need] = spec;
    const extra = Object.keys(args || {}).find((k) => args[k] !== undefined && !takes.includes(k));
    if (extra) return refuse('invalid_args', `${m} has no argument "${extra}"; it takes ${takes.join(', ') || 'none'}`);
    const missing = need.find((k) => args?.[k] === undefined || args[k] === null);
    if (missing) return refuse('invalid_args', `${m}: missing ${missing}`);
    if (m === 'net.fetch') return refuse('unavailable', `net.fetch ${NOT_HERE}`);
    return mock.invoke(m, args);
  };
  window.barebone = {
    ready: Promise.resolve(), allowed: new Set(cfg.allowed || []), platform: 'android',
    supports: (id) => Object.hasOwn(methods, String(id)), capabilities: () => Promise.resolve(capabilityStates()), invoke,
    subscribe: (event, cb) => mock.subscribe(event, cb),
  };
  mock.install(window);

  // While the Agent is in the background the frame gets no animation frames; checks must still finish.
  if (cfg.check) {
    const raf = window.requestAnimationFrame.bind(window);
    window.requestAnimationFrame = (fn) => { let ran = false; const once = (t) => { if (!ran) { ran = true; fn(t); } }; setTimeout(() => once(performance.now()), 50); return raf(once); };
    // Dialogs would stop the check.
    window.alert = () => {}; window.confirm = () => false; window.prompt = () => null;
  }

  try { new PerformanceObserver(() => { last = performance.now(); }).observe({ type: 'resource' }); } catch (e) { /* settles on time alone */ }
  const sleep = (ms) => new Promise((r) => { setTimeout(r, ms); });
  /** Waits until nothing has loaded for 400 ms, at most 5 s. */
  const settle = async () => { const t0 = performance.now(); await sleep(500); while (performance.now() - last < 400 && performance.now() - t0 < 5000) await sleep(50); };

  const visible = (el) => { const r = el.getBoundingClientRect(); const s = getComputedStyle(el); return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none' && s.pointerEvents !== 'none'; };
  const label = (el) => `${el.tagName.toLowerCase()}${el.id ? `#${el.id}` : ''} "${(el.innerText || el.value || el.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 30)}"`;
  /** Clicks the first controls on the page and warns about the ones that do nothing (as the launcher's own verify does). */
  async function clickAround() {
    let effects = 0;
    const seen = new MutationObserver((l) => { effects += l.length; });
    seen.observe(document, { subtree: true, childList: true, attributes: true, characterData: true });
    addEventListener('submit', (e) => { e.preventDefault(); effects++; }, true);
    addEventListener('click', (e) => { const a = e.target.closest?.('a[href]'); if (a && !a.getAttribute('href').startsWith('#')) e.preventDefault(); }, true);
    window.open = () => { effects++; return null; };
    const els = [...document.querySelectorAll('button,[role=button],[role=tab],[role=switch],a[href^="#"],[data-action],input[type=checkbox],summary')]
      .filter((el) => visible(el) && !el.disabled && !el.closest('[data-bb-destructive],[data-tone=destructive]')).slice(0, 12);
    for (const el of els) {
      if (!el.isConnected || !visible(el)) continue;
      seen.takeRecords();
      effects = 0;
      const was = [location.hash, calls, document.activeElement, el.checked, document.querySelectorAll('dialog[open]').length];
      el.click();
      await sleep(150);
      effects += seen.takeRecords().length;
      const now = [location.hash, calls, document.activeElement, el.checked, document.querySelectorAll('dialog[open]').length];
      if (!effects && was.every((v, i) => v === now[i])) finding('warn', 'smoke', `${label(el)}: a click changed nothing; is a handler attached?`);
    }
    seen.disconnect();
  }

  async function inspect() {
    await settle();
    const d = document.documentElement;
    const rendered = { title: clip(document.title, 200), text: clip(document.body?.innerText || '', 2000), elements: document.getElementsByTagName('*').length };
    if (d.scrollWidth > d.clientWidth + 1) finding('warn', 'layout', `horizontal overflow at ${d.clientWidth}px (scrollWidth > clientWidth)`);
    await clickAround();
    await sleep(100);
    say({ type: 'inspected', rendered });
  }

  async function test(files) {
    for (let i = 0; i < 60 && !self.__bareboneTestRun; i++) await sleep(50);
    if (!self.__bareboneTestRun) { say({ type: 'tested', state: null }); return; }
    self.__bareboneTestRun(files, null);
    const state = self.__bareboneTestState;
    for (let t = 0; t < 300 && !state.done; t++) await sleep(100);
    say({ type: 'tested', state: JSON.parse(JSON.stringify(state)) });
  }

  addEventListener('message', (e) => {
    if (e.origin !== cfg.agent || e.source !== window.parent) return;
    if (e.data?.type === 'inspect') inspect();
    if (e.data?.type === 'test') test(e.data.files);
    if (e.data?.type === 'chosen' || e.data?.type === 'real-result') answer(e.data);
    if (e.data?.type === 'real-event') mock.deliver(e.data.name, e.data.payload);
  });
  addEventListener('load', () => say({ type: 'loaded' }));
})();
