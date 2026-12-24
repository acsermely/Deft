// The first page of the draft frame: takes an app's files from the Agent (its parent page), stores them for sw.js, and
// opens the app in its place. This origin is separate from the Agent's, so a draft can never reach the Agent's key or
// chats, and it starts with empty storage every time.
const CACHE = 'draft';
// draft.<site> (Preview) and check.<site> (app_verify) only ever talk to agent.<site>.
const AGENT = `${location.protocol}//${location.host.replace(/^(draft|check)\./, 'agent.')}`;
const TYPES = {
  html: 'text/html; charset=utf-8', htm: 'text/html; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8',
  json: 'application/json', svg: 'image/svg+xml', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', webp: 'image/webp', gif: 'image/gif',
  avif: 'image/avif', ico: 'image/x-icon', woff2: 'font/woff2', woff: 'font/woff', ttf: 'font/ttf', wasm: 'application/wasm', mp3: 'audio/mpeg',
  ogg: 'audio/ogg', wav: 'audio/wav', mp4: 'video/mp4', webm: 'video/webm', md: 'text/plain; charset=utf-8', txt: 'text/plain; charset=utf-8',
};
const PROBE = '<script src="/__boot/config.js"></script><script src="/__boot/mock.js"></script><script src="/__boot/probe.js"></script><script src="/__boot/look.js"></script>';

// The policy the launcher gives agent-made apps (CspBuilder.kt), except that the Agent may frame this one.
const csp = (wasm) => `default-src 'none'; script-src 'self' https:${wasm ? " 'wasm-unsafe-eval'" : ''}; style-src 'self' https:; `
  + "img-src 'self' data: blob: https:; font-src 'self' https:; media-src 'self' blob: mediastream: https:; connect-src 'self' https: wss:; "
  + `worker-src 'self'; manifest-src 'none'; object-src 'none'; frame-src https:; child-src 'none'; frame-ancestors ${AGENT}; base-uri 'none'; `
  + "form-action 'none'; require-trusted-types-for 'script'; trusted-types barebone default";

const withProbe = (html) => {
  const at = html.match(/<head[^>]*>/i) || html.match(/<html[^>]*>/i) || html.match(/<!doctype[^>]*>/i);
  const i = at ? at.index + at[0].length : 0;
  return html.slice(0, i) + PROBE + html.slice(i);
};

async function wipe() {
  localStorage.clear();
  sessionStorage.clear();
  for (const k of await caches.keys()) await caches.delete(k);
  for (const db of (await indexedDB.databases?.()) || []) await new Promise((r) => { const q = indexedDB.deleteDatabase(db.name); q.onsuccess = q.onerror = q.onblocked = r; });
}

async function load({ files, start, config }) {
  await wipe();
  const cache = await caches.open(CACHE);
  const policy = csp(config.wasm);
  const put = (path, body, type) => cache.put(path, new Response(body, { headers: { 'content-type': type, 'content-security-policy': policy, 'cache-control': 'no-store' } }));
  await Promise.all(files.map(({ path, data }) => {
    const type = TYPES[path.split('.').pop().toLowerCase()] || 'application/octet-stream';
    return put(`/${path}`, type.startsWith('text/html') ? withProbe(new TextDecoder().decode(data)) : data, type);
  }));
  await put('/__boot/config.js', `self.__draft=${JSON.stringify({ ...config, agent: AGENT })};`, TYPES.js);
  location.replace(start);
}

(async () => {
  if (window.parent === window) return;
  const say = (m) => window.parent.postMessage({ draft: true, ...m }, AGENT);
  try {
    await navigator.serviceWorker.register('/__boot/sw.js', { scope: '/' });
    await navigator.serviceWorker.ready;
    window.addEventListener('message', (e) => {
      if (e.origin === AGENT && e.source === window.parent && e.data?.type === 'load') load(e.data).catch((x) => say({ type: 'failed', message: String(x?.message || x) }));
    });
    say({ type: 'ready' });
  } catch (x) { say({ type: 'failed', message: String(x?.message || x) }); }
})();
