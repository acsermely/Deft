// Offline copy of the app: the newest files when there is a network, the last saved ones when there is not.
const CACHE = 'offline-v1';
const SHELL = [
  './',
  './app.css',
  './main.js',
  './manifest.json',
  './recorder.js',
  './runs.js',
  './track.js',
  './view.js',
  '/_barebone/v1/app.js',
  '/_barebone/v1/base.css',
  '/_barebone/v1/bridge.js',
  '/_barebone/v1/components.css',
  '/_barebone/v1/core.js',
  '/_barebone/v1/dom.js',
  '/_barebone/v1/elements.js',
  '/_barebone/v1/motion.js',
  '/_barebone/v1/sheet.js',
  '/_barebone/v1/store.js',
  '/_barebone/v1/theme.css',
  '/_barebone/v1/tokens.css',
];
const LIBS = [];

self.addEventListener('install', (e) => e.waitUntil(
  caches.open(CACHE).then((c) => c.addAll([...SHELL, ...LIBS])).then(() => self.skipWaiting()),
));

self.addEventListener('activate', (e) => e.waitUntil(
  caches.keys()
    .then((names) => Promise.all(names.filter((n) => n.startsWith('offline-') && n !== CACHE).map((n) => caches.delete(n))))
    .then(() => self.clients.claim()),
));

async function networkFirst(request) {
  const cache = await caches.open(CACHE);
  try {
    const answer = await fetch(request);
    if (answer.status === 200) await cache.put(request, answer.clone());
    return answer;
  } catch (e) {
    const saved = await cache.match(request, { ignoreSearch: request.mode === 'navigate' });
    if (saved) return saved;
    throw e;
  }
}

self.addEventListener('fetch', (e) => {
  const own = new URL(e.request.url).origin === self.location.origin;
  if (e.request.method === 'GET' && (own || LIBS.includes(e.request.url))) e.respondWith(networkFirst(e.request));
});
