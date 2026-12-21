// Serves the draft boot.js stored, at the site's root, so the app sees the same URLs as when it is installed.
// /_barebone/v1/ and the frame's own /__boot/ files come from the network (except config.js, which boot.js writes).
const CACHE = 'draft';

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (url.origin !== location.origin) return;
  if (url.pathname.startsWith('/_barebone/v1/')) return;
  if (url.pathname.startsWith('/__boot/') && url.pathname !== '/__boot/config.js') return;
  e.respondWith(serve(e, url));
});

async function serve(e, url) {
  const path = url.pathname.endsWith('/') ? `${url.pathname}index.html` : url.pathname;
  const hit = await (await caches.open(CACHE)).match(path);
  if (hit) return hit;
  // The page cannot see the status of a failed import, so tell it.
  if (/\.(js|css|html|json)$/.test(path)) {
    const client = await self.clients.get(e.clientId || e.resultingClientId);
    client?.postMessage({ missing: path });
  }
  return new Response('Not found', { status: 404 });
}
