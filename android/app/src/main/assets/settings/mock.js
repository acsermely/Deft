// In-memory stand-in for the native bridge, used only when the page is opened outside the app.
// It answers with the same reply and event shapes as SettingsBridge.kt.
import { sampleDb } from './mock-data.js';

const HEX = /^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/;

function fail(code, message) {
  return Object.assign(new Error(message), { code });
}

function parseOr(text) {
  try {
    return JSON.parse(text);
  } catch (e) {
    return { method: '' };
  }
}

/** Builds the method table over one database. emit(topic) tells the page something changed. */
function handlersFor(db, emit) {
  const S = db.state;
  const keyOf = (a) => a.id || `p:${a.slug}`;
  const find = (p) => {
    const a = db.apps.find((x) => (p.id ? x.id === p.id : x.slug === p.slug));
    if (!a) throw fail('not_found', 'unknown app');
    return a;
  };
  const det = (p) => db.details[keyOf(find(p))];
  const setIn = (obj, p, keys) => { for (const k of keys) if (p[k] !== undefined) obj[k] = p[k]; };
  const changed = (topic) => (emit(topic), null);
  const grantCount = (a) => db.details[keyOf(a)].grants.filter((g) => g.granted).length;

  return {
    'state.get': () => structuredClone(S),
    'theme.set': (p) => {
      if (p.accent === undefined && p.appearance === undefined) throw fail('bad_params', 'accent or appearance is required');
      setIn(S.theme, p, ['accent', 'appearance']);
      return changed('config');
    },
    'theme.reduceTransparency': (p) => { S.theme.reduceTransparency = !!p.on; return changed('config'); },
    'theme.monochromeIcons': (p) => { S.theme.monochromeIcons = !!p.on; return changed('config'); },
    'home.set': (p) => {
      if (p.wallpaper !== undefined && !HEX.test(p.wallpaper)) throw fail('bad_params', 'wallpaper must be a #hex colour');
      setIn(S.home, p, ['typeScale', 'recentsCount', 'wallpaper', 'searchCenter']);
      S.home.typeScale = Math.min(1.4, Math.max(0.8, S.home.typeScale));
      S.home.recentsCount = Math.min(8, Math.max(0, Math.round(S.home.recentsCount)));
      return changed('config');
    },
    'links.set': (p) => { setIn(S.links, p, ['fallbackBrowser', 'customTabs']); return changed('config'); },
    'limits.set': (p) => { setIn(S.limits, p, Object.keys(S.limits)); return changed('config'); },
    'agent.set': (p) => {
      setIn(S.agent, p, ['model', 'effort', 'fast', 'webRead', 'maxTokens', 'contextWindow']);
      S.agent.modelKnown = S.agent.models.some((m) => m.id === S.agent.model);
      return changed('agent');
    },
    'agent.signIn': () => { Object.assign(S.agent, { signedIn: true, keySource: 'sign_in' }); return changed('agent'); },
    'agent.pasteKey': () => { Object.assign(S.agent, { signedIn: true, keySource: 'pasted' }); return changed('agent'); },
    'agent.signOut': () => { Object.assign(S.agent, { signedIn: false, keySource: null }); return changed('agent'); },
    'apps.list': () => db.apps.map((a) => ({ ...a, grantCount: grantCount(a) })),
    'apps.detail': (p) => {
      const a = find(p);
      return { app: { ...a, grantCount: grantCount(a) }, ...det(p) };
    },
    'apps.open': () => null,
    'apps.setGrant': (p) => {
      const a = find(p);
      const d = db.details[keyOf(a)];
      if (p.cap === 'background') { d.background.granted = p.level !== 'DENIED'; return changed('grants'); }
      const g = d.grants.find((x) => x.cap === p.cap);
      if (g) { g.level = p.level; g.granted = p.level !== 'DENIED'; return changed('grants'); }
      const s = d.special.find((x) => x.cap === p.cap);
      if (!s) throw fail('bad_params', 'the app does not declare that capability');
      if (p.level !== 'DENIED') throw fail('bad_params', 'special access is granted through review');
      s.granted = false;
      return changed('grants');
    },
    'apps.reviewSpecial': () => null,
    'apps.setTools': (p) => { det(p).tools.enabled = !!p.on; return changed('apps'); },
    'apps.forgetOpenWith': (p) => { const d = det(p); d.openWith = d.openWith.filter((o) => o.key !== p.key); return changed('apps'); },
    'apps.clearFolder': () => null,
    'apps.clearCache': () => null,
    'apps.runBackground': (p) => {
      det(p).background.runs.unshift({ at: Date.now(), result: 'manual · finished · 0.5 s' });
      return changed('apps');
    },
    'apps.uninstall': (p) => { const a = find(p); db.apps = db.apps.filter((x) => x !== a); return changed('apps'); },
    'apps.exportProject': (p) => `Exported to Downloads/${p.slug}.zip`,
    'apps.deleteProject': (p) => { db.apps = db.apps.filter((x) => x.slug !== p.slug); return changed('apps'); },
    'apps.resetGrants': (p) => {
      det(p).grants.forEach((g) => { g.level = 'DENIED'; g.granted = false; });
      return changed('grants');
    },
    'log.list': (p) => {
      const rows = db.log.filter((e) => !p.id || e.appId === p.id);
      const counts = new Map();
      for (const e of rows) counts.set(e.appId, { appId: e.appId, appName: e.appName, count: (counts.get(e.appId)?.count || 0) + 1 });
      return {
        summary: [...counts.values()],
        entries: rows.slice(0, p.limit || 200),
        gmsNote: 'Calls handled by Google Play services are not listed here.',
      };
    },
    'config.files': () => Object.keys(db.files),
    'config.read': (p) => {
      if (!(p.path in db.files)) throw fail('not_found', 'no such file');
      return db.files[p.path];
    },
    'config.write': (p) => { db.files[p.path] = String(p.body ?? ''); return null; },
    'config.reset': (p) => {
      for (const f of p.file ? [p.file] : Object.keys(db.defaults)) db.files[f] = db.defaults[f];
      return changed('config');
    },
    'device.resetTier': () => null,
    'open.androidSettings': () => null,
    'open.setup': () => null,
    'open.defaultApps': () => null,
    'open.url': () => null,
  };
}

function answer(handlers, req) {
  const fn = handlers[req.method];
  if (!fn) return { id: req.id, ok: false, error: { code: 'unknown_method', message: `unknown method: ${req.method}` } };
  try {
    return { id: req.id, ok: true, result: fn(req.params || {}) };
  } catch (e) {
    return { id: req.id, ok: false, error: { code: e.code || 'failed', message: e.message } };
  }
}

/** Same postMessage / onmessage contract as the injected bbSettings object. */
export function createMock() {
  const db = sampleDb();
  const transport = { onmessage: null, postMessage: null };
  const emit = (topic) => queueMicrotask(() => transport.onmessage?.({ data: JSON.stringify({ event: 'changed', topic }) }));
  const handlers = handlersFor(db, emit);
  transport.postMessage = (text) => {
    const req = parseOr(text);
    queueMicrotask(() => transport.onmessage?.({ data: JSON.stringify(answer(handlers, req)) }));
  };
  return transport;
}
