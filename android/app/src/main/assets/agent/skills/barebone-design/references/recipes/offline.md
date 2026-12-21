# Offline: the app's own service worker

Offline mode is handled by a service worker, the standard web way. Each app has its own `sw.js`: a worker belongs to one origin, so it sees only that app's files and its cache is the app's own.

## When the app needs one

- **A hosted website** (everything in `samples/`, any published app): always. Without it the app does not open at all when the phone has no internet.
- **An app made with the Agent**: its files are on the phone, so it opens offline already. Add a worker when it loads a library from a CDN, or remote images or fonts it cannot do without.
- Data from the network (weather, a feed, a chat reply) is not the worker's job: keep the last answer in `store()` (`references/recipes/persistence.md`), show it with its age, and say that the phone is offline.

## The worker

`sw.js`, next to `index.html`:

```js
// Offline copy of the app: the newest files when there is a network, the last saved ones when there is not.
const CACHE = 'offline-v1';
const SHELL = ['./', './app.css', './main.js'];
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
```

Register it in `main.js`:

```js
if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => undefined);
```

## Rules

- **Network first for the app's own files.** Cache first keeps showing the old version after an edit or a deploy.
- `SHELL`: every file the first screen needs, your own modules and the `/_barebone/v1/` files the page links included. The page's first load happens before the worker runs, so a file that is not listed is saved only the next time it loads. One wrong path makes the whole install fail.
- `LIBS`: the full, pinned CDN URLs the app imports, and the files those import in turn.
- Never save answers that hold keys, tokens or private data. This worker saves only the app's own files and `LIBS`; keep it that way.
- Lint warns FL303 (not reachable from index.html) for `sw.js`: expected, because the browser loads it. Keep the file.
- A service worker needs `https:` (or localhost).
- Check it: open the app once online, turn the network off, close and reopen it. `app_verify` and Preview do not show whether a worker works.
