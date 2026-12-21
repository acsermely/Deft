// In-memory stand-in for the native host, used only when the page is opened outside the app (a desktop browser).
// It follows the same request, reply and event shapes as the real bbAgent channel and simulates streaming, an apply
// step, questions, consent, errors, sessions, workspaces and attachments so every state of the page can be looked at.
// Query switches for the preview: ?signedout, ?empty (open on an empty tab), ?refused, ?error.

import { SAMPLE, createDb, fail, dot } from './mock-data.js';

function handlersFor(db, push, { started, snapshot }) {
  const timers = new Set();
  const later = (fn, ms) => { const t = setTimeout(() => { timers.delete(t); fn(); }, ms); timers.add(t); return t; };
  const tabOf = (tid) => { const t = db.tabs.find((x) => x.id === tid); if (!t) throw fail('not_found', 'unknown tab'); return t; };
  const sel = () => db.tabs.find((t) => t.id === db.selectedId) || db.tabs[0];
  const line = (t, role, text, attachments = []) => { const l = { id: db._id('l'), role, text, attachments }; t.lines.push(l); return l; };
  const settle = (t, state = 'idle') => { t.busy = false; t.state = state; t.sessionBlank = false; };

  function stream(t, l, text, done, step = 7, ms = 28) {
    let i = 0;
    const go = () => {
      i = Math.min(text.length, i + step);
      l.text = text.slice(0, i);
      push();
      if (i < text.length) later(go, ms); else done();
    };
    go();
  }

  function run(t, text) {
    t.busy = true;
    t.state = 'working';
    t.error = null;
    t.contextTokens += 1800;
    const lower = text.toLowerCase();
    push();
    const think = line(t, 'reasoning', 'Thinking…');
    later(() => {
      t.lines = t.lines.filter((x) => x !== think);
      const real = line(t, 'reasoning', '');
      stream(t, real, 'The user wants a change. Look at the files first, then write the smallest edit.', () => {
      const tool = line(t, 'tool', 'Reading files…');
      push();
      later(() => {
        line(t, 'tool', 'Reading index.html…');
        later(() => {
          line(t, 'tool', 'Writing timer.js…');
          push();
          later(() => {
            if (lower.includes('error')) {
              settle(t);
              t.error = { title: 'HTTP 402', message: 'No OpenRouter credits for this model. Switch to the free model in Settings, or add credits on openrouter.ai.', action: 'settings', code: 'NO_CREDITS', display: 'NO_CREDITS: No OpenRouter credits (HTTP 402)', http: 402 };
              push();
              return;
            }
            const a = line(t, 'assistant', '');
            const body = lower.includes('short') ? 'Done. Nothing else is needed.' : SAMPLE;
            stream(t, a, body, () => {
              if (lower.includes('ask')) {
                settle(t, 'needs_apply');
                t.pending = true;
                t.pendingTools = [
                  { id: 'p1', name: 'ask.user', kind: 'QUESTION', preview: '', questions: [{ header: 'Layout', prompt: 'Where should the timer go?', options: ['A new tab', 'On the main page', 'In a dialog'] }], consentCaps: [] },
                  { id: 'p2', name: 'ask.user', kind: 'QUESTION', preview: '', questions: [{ header: 'Sound', prompt: 'Play a sound when it ends?', options: ['Yes', 'No'] }], consentCaps: [] },
                ];
              } else if (lower.includes('data')) {
                settle(t, 'needs_apply');
                t.pending = true;
                t.pendingTools = [{ id: 'p3', name: 'apps.preview', kind: 'CONSENT', preview: 'The preview of notes can read its contacts and calendar to check the page. The agent will see what it shows.\n\nAllow once for this app and chat?', consentCaps: ['contacts.read'], consentTitle: "Share this app's data with the AI?" }];
              } else if (lower.includes('write') || lower.includes('build') || lower.includes('timer')) {
                settle(t, 'needs_apply');
                t.pending = true;
                t.pendingTools = [
                  { id: 'p4', name: 'files.write', kind: 'WRITE', preview: 'timer.js (new, 14 lines)\n+ import { signal } from "/_barebone/v1/core.js";\n+ export const left = signal(60);\n+ export function tick() {\n+   left.value = Math.max(0, left.value - 1);\n+ }', consentCaps: [] },
                  { id: 'p5', name: 'files.edit', kind: 'WRITE', preview: 'index.html\n- <title>Notes</title>\n+ <title>Notes and timer</title>', consentCaps: [] },
                ];
              } else {
                settle(t);
              }
              push();
            });
          }, 500);
        }, 450);
      }, 450);
      });
    }, 700);
  }

  const afterAnswer = (t, text) => {
    t.pending = false;
    t.pendingTools = [];
    t.busy = true;
    t.state = 'working';
    push();
    later(() => { const a = line(t, 'assistant', ''); stream(t, a, text, () => { settle(t); push(); }); }, 300);
  };

  return {
    'state.get': () => { started(); return snapshot(); },
    send: (p) => {
      const t = tabOf(p.tabId);
      if (t.busy) throw fail('failed', 'This workspace is still working');
      const text = String(p.text || '').trim();
      if (!text && !t.staged.length) throw fail('bad_params', 'nothing to send');
      line(t, 'user', text, t.staged.map((s) => ({ kind: s.kind, name: s.name, thumb: s.thumb })));
      t.staged = [];
      t.sessionBlank = false;
      db.drafts[t.id] = '';
      run(t, text);
      return { sent: true };
    },
    stop: () => { for (const x of timers) clearTimeout(x); timers.clear(); const t = sel(); t.busy = false; t.state = 'idle'; push(); return null; },
    apply: () => { const t = sel(); afterAnswer(t, 'Applied both edits. The timer is in `timer.js`.'); return null; },
    reject: () => { const t = sel(); afterAnswer(t, 'Okay, I left that out.'); return null; },
    answer: (p) => { const t = sel(); if (!Array.isArray(p.answers)) throw fail('bad_params', 'answers'); afterAnswer(t, `Got it: ${p.answers.join(', ')}.`); return null; },
    consent: (p) => { const t = sel(); afterAnswer(t, p.allow ? 'Thanks, checking the preview with your data.' : 'Understood, I will use the sandbox only.'); return null; },
    compact: () => { const t = sel(); t.contextTokens = Math.round(t.contextTokens * 0.25); push(); return null; },
    newChat: (p) => {
      const t = tabOf(p.tabId);
      const s = { id: db._id('s'), title: 'New chat', updatedAt: Date.now(), busy: false, pending: false, unread: false, saved: false };
      t.sessions = [s, ...t.sessions.filter((x) => x.saved)];
      Object.assign(t, { sessionId: s.id, sessionTitle: 'New chat', sessionBlank: true, lines: [], contextTokens: 0, error: null });
      push();
      return null;
    },
    clearHome: () => { const t = tabOf('home'); t.lines = []; t.sessionBlank = true; t.contextTokens = 0; push(); return null; },
    select: (p) => { tabOf(p.id); db.selectedId = p.id; push(); return null; },
    selectSession: (p) => {
      const t = sel();
      const s = t.sessions.find((x) => x.id === p.id);
      if (!s) throw fail('not_found', 'unknown chat');
      Object.assign(t, { sessionId: s.id, sessionTitle: s.title, lines: [{ id: db._id('l'), role: 'assistant', text: `This is the chat **${s.title}**.`, attachments: [] }], sessionBlank: false });
      push();
      return null;
    },
    deleteSession: (p) => { const t = sel(); t.sessions = t.sessions.filter((x) => x.id !== p.id); push(); return null; },
    openEmpty: () => {
      const e = { ...db.tabs.find((t) => t.id === 'empty1'), id: db._id('e'), lines: [], staged: [] };
      e.workspaceId = e.id;
      db.tabs = db.tabs.filter((t) => !(t.empty && t.id === 'empty1' && db.tabs.filter((x) => x.empty).length > 0)).concat([e]);
      db.selectedId = e.id;
      push();
      return null;
    },
    bind: (p) => {
      const t = tabOf(p.tabId);
      Object.assign(t, { empty: false, workspaceId: p.slug, title: p.slug, sessionId: db._id('s'), sessionTitle: 'New chat', sessionBlank: true, sessions: [{ id: db._id('s'), title: 'New chat', updatedAt: Date.now(), busy: false, pending: false, unread: false, saved: false }], lines: [] });
      t.sessionId = t.sessions[0].id;
      push();
      return null;
    },
    open: () => null,
    close: (p) => { db.tabs = db.tabs.filter((t) => t.id !== p.tabId); if (!db.tabs.some((t) => t.id === db.selectedId)) db.selectedId = 'home'; push(); return null; },
    createWorkspace: (p) => {
      const name = String(p.name || '');
      if (!/^[a-z0-9][a-z0-9-]*$/.test(name)) throw fail('bad_params', 'Use lowercase letters, digits and dashes');
      if (db.workspaces.all.some((w) => w.slug === name)) throw fail('failed', `app ${name} already exists`);
      db.workspaces.all.push({ slug: name, name });
      db.workspaces.recent.unshift({ slug: name, name });
      const t = sel();
      if (t.empty) handlers.bind({ tabId: t.id, slug: name });
      push();
      return { slug: name };
    },
    setDraft: (p) => { db.drafts[p.tabId] = p.text; return null; },
    dismissRefused: () => { db.refused = null; push(); return null; },
    markSeen: (p) => { const t = tabOf(p.tabId); t.unread = false; push(); return null; },
    'attach.pick': (p) => {
      const t = tabOf(p.tabId);
      if (t.staged.length >= db.maxAttachments) throw fail('failed', 'Up to 4 attachments per message');
      if (p.kind === 'photos') t.staged.push({ id: db._id('a'), kind: 'image', name: 'photo.jpg', thumb: dot(['#7a7', '#a77', '#77a'][t.staged.length % 3]) });
      else if (p.kind === 'files') t.staged.push({ id: db._id('a'), kind: t.staged.length % 2 ? 'text' : 'pdf', name: t.staged.length % 2 ? 'notes-from-the-meeting.txt' : 'spec.pdf' });
      else throw fail('bad_params', 'kind');
      push();
      return { added: 1, problems: [] };
    },
    'attach.remove': (p) => { const t = tabOf(p.tabId); t.staged = t.staged.filter((s) => s.id !== p.id); push(); return null; },
    'voice.start': (p) => {
      db.listening = true;
      db.partial = '';
      const words = ['make', 'the', 'timer', 'bigger'];
      let i = 0;
      const step = () => {
        if (!db.listening) return;
        i += 1;
        db.partial = words.slice(0, i).join(' ');
        if (i >= words.length) { db.drafts[p.tabId] = ((db.drafts[p.tabId] || '').trimEnd() + ' ' + db.partial).trim(); db.listening = false; db.partial = null; }
        push();
        if (db.listening) later(step, 500);
      };
      push();
      later(step, 500);
      return null;
    },
    'voice.stop': () => { db.listening = false; db.partial = null; push(); return null; },
    'settings.set': (p) => {
      for (const k of ['model', 'effort', 'fast']) if (p[k] !== undefined) db.agent[k] = p[k];
      push();
      return null;
    },
    signIn: () => { db.signedIn = true; push(); return null; },
    pasteKey: () => { db.signedIn = true; push(); return null; },
    'preview.open': (p) => { db.previewOpen = true; db.previewSlug = p.slug; push(); return null; },
    'preview.close': () => { db.previewOpen = false; db.previewSlug = null; push(); return null; },
    'app.open': () => null,
    'notifications.ask': () => { db.notificationsAllowed = true; push(); return null; },
    copy: (p) => { try { navigator.clipboard?.writeText(String(p.text)); } catch (e) { /* the desktop preview has no clipboard permission */ } return null; },
    'open.url': (p) => { if (!/^https:\/\//i.test(String(p.url))) throw fail('bad_params', 'https only'); return null; },
    'open.settings': () => null,
    'error.action': () => null,
  };
}

let handlers;

/** Same postMessage / onmessage contract as the injected bbAgent object. */
export function createMock() {
  const db = createDb();
  const transport = { onmessage: null, postMessage: null };
  let started = false; // nothing is pushed until the first message
  let timer = 0;
  // Like native: a full `state` first, then `tab` / `lines` / `meta` / `voice` events from a diff against what was sent.
  const seqs = new Map();
  let sent = null; // { tabs: Map id -> clone, rest: JSON of the non-tab, non-voice fields, voice: JSON }
  const bump = (id) => { seqs.set(id, (seqs.get(id) || 0) + 1); return seqs.get(id); };
  const voiceOf = (d) => ({ listening: d.listening, partial: d.partial, dictationError: d.dictationError });
  const metaOf = (d) => { const { tabs, listening, partial, dictationError, ...m } = d; return { ...m, tabIds: tabs.map((t) => t.id) }; };
  const snapshot = () => {
    const { _id, _err, ...data } = db;
    const d = structuredClone(data);
    for (const t of d.tabs) t.seq = bump(t.id);
    sent = { tabs: new Map(d.tabs.map((t) => [t.id, structuredClone(t)])), meta: JSON.stringify(metaOf(d)), voice: JSON.stringify(voiceOf(d)) };
    return d;
  };
  const send = (event, data) => transport.onmessage?.({ data: JSON.stringify({ event, data }) });
  const emit = () => {
    if (!sent) { send('state', snapshot()); return; }
    const { _id, _err, ...data } = db;
    const d = structuredClone(data);
    for (const t of d.tabs) {
      const old = sent.tabs.get(t.id);
      if (!old) { t.seq = bump(t.id); send('tab', t); sent.tabs.set(t.id, structuredClone(t)); continue; }
      const { lines: oldLines, seq, ...oldRest } = old;
      const { lines, ...rest } = t;
      const fields = JSON.stringify(rest) !== JSON.stringify(oldRest);
      const had = new Map(oldLines.map((l) => [l.id, JSON.stringify(l)]));
      const upsert = lines.filter((l) => had.get(l.id) !== JSON.stringify(l));
      const keep = new Set(lines.map((l) => l.id));
      const remove = oldLines.filter((l) => !keep.has(l.id)).map((l) => l.id);
      if (!fields && !upsert.length && !remove.length) continue;
      const n = bump(t.id);
      send('lines', { tabId: t.id, seq: n, tab: fields ? { ...rest, seq: n } : undefined, upsert, remove });
      sent.tabs.set(t.id, { ...structuredClone(t), seq: n });
    }
    const meta = JSON.stringify(metaOf(d));
    if (meta !== sent.meta) { sent.meta = meta; send('meta', metaOf(d)); }
    const voice = JSON.stringify(voiceOf(d));
    if (voice !== sent.voice) { sent.voice = voice; send('voice', voiceOf(d)); }
    for (const id of [...sent.tabs.keys()]) if (!d.tabs.some((t) => t.id === id)) sent.tabs.delete(id);
  };
  const push = () => {
    if (!started || timer) return;
    timer = setTimeout(() => { timer = 0; emit(); }, 50);
  };
  handlers = handlersFor(db, push, { started: () => { started = true; }, snapshot });
  if (db._err) db.tabs[0].error = { title: 'CONTEXT_OVERFLOW', message: 'prompt exceeds context window (HTTP 400)', action: null };
  transport.postMessage = (text) => {
    let req;
    try { req = JSON.parse(text); } catch (e) { return; }
    const fn = handlers[req.method];
    let out;
    if (!fn) out = { id: req.id, ok: false, error: { code: 'unknown_method', message: `unknown method: ${req.method}` } };
    else {
      try {
        out = { id: req.id, ok: true, result: fn(req.params || {}) };
      } catch (e) {
        out = { id: req.id, ok: false, error: { code: e.code || 'failed', message: e.message } };
      }
    }
    queueMicrotask(() => transport.onmessage?.({ data: JSON.stringify(out) }));
  };
  return transport;
}
