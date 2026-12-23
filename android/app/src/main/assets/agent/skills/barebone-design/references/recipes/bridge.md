# Recipes: manifest, bridge, special pages

## manifest.json

```json
{
  "barebone": 1,
  "id": "screen-time",
  "name": "Screen Time",
  "version": "1.0.0",
  "profile": "myapp",
  "start_url": "./index.html",
  "capabilities": [
    { "id": "sensors", "reason": "Count the steps you walk today" }
  ]
}
```

`capabilities` lists only what the app calls, each with a plain-language `reason` the user reads on the consent screen. Ids come from `docs_read path=js-bridge`; never invent one. A restyle never changes the manifest.

## Bridge calls (FL200) during a restyle

Pages that call `window.barebone` directly get FL200. The `call()` form is in `docs_read path=js-bridge`:

| Raw form | `call()` form (`import { ready, call, on, has } from '/_barebone/v1/bridge.js'`) |
|---|---|
| `await barebone.ready` | `await ready()` |
| `barebone.invoke('m', args)` | `call('m', args)` |
| `window.__bareboneOnBack = () => closed()` | `back(() => closed())` from `/_barebone/v1/app.js`. Return exactly `true` when you handled Back; keep the returned `off()` if the handler is temporary. |
| `const id = barebone.subscribe('e', fn)` | `const off = on('e', fn)`; call `off()` to stop. There is no subscription id. |

The method list, the argument shapes and the store and bridge APIs are in `docs_read path=js-bridge` and `docs_read path=runtime`.

`call(m, a)` is `barebone.invoke(m, a || {})` and `on(e, fn)` is `barebone.subscribe(e, fn)`: same promise, same payload, same event names. So a one-to-one swap changes nothing. Outside the launcher `call()` rejects with `code: 'bridge_not_ready'` (it also prints "Open in Barebone") and `on()` returns a no-op.

Presence guard without FL200: `inLauncher()` (the bridge exists), from `bridge.js`. `if (!inLauncher()) { showBrowserPath(); return; }`. FL200 is fine to leave when the guard picks a different code path, for example a page that also runs in a plain browser: `if (!window.barebone) { showBrowserPath(); return; }`. The browser path itself (what each feature falls back to) is in `references/recipes/web.md`. Replace the guard when it only asks "does this phone have it?" with `supports(id)` after `await ready()` (true when this build and platform have the capability, method or event; it says nothing about grants), or catch the rejection. Do not use `has(prefix)` for this: it reports only what is granted right now, so a feature gated on it is never asked for. A small helper keeps call sites clean:

```js
import { call } from '/_barebone/v1/bridge.js';
// Returns the result, or the fallback when the bridge is missing or the call fails.
export const tryCall = (m, a, fallback = null) => call(m, a).catch(() => fallback);
```

Is replacing raw calls in scope for a restyle? Yes when it is mechanical (a one-to-one swap, same method and arguments) and lint points at it. If the code stores subscription ids, polls for the bridge or branches on it being missing, leave the warning and say so. Warnings do not fail lint. Never change what a call does while restyling.

## Wallpaper pages (manifest `wallpaper.page`)

A wallpaper is a canvas the launcher runs behind the home screen. Use the same tokens as an app (`--bb-bg`, `--bb-label`, `--bb-accent`: read them with `getComputedStyle` for canvas drawing and redraw on theme change), but:

- Motion is minimal or none. No `data-bb-enter`, no `motion.js`, no springs. Redraw only when something changed (once a second for a clock, not every frame) and avoid a free-running `requestAnimationFrame` loop. The launcher runs the page only while the home or lock screen is visible.
- Battery first: no blur or large shadows, one canvas, no polling.
- Folder layout. FL003 rejects `..` in a path, so a module the page shares with the main page lives in the wallpaper's folder. Main page `index.html` may import `./wallpaper/clock.js` (downwards is fine); `wallpaper/main.js` imports `./clock.js`. Never `../clock.js`.

```
index.html  main.js      imports ./wallpaper/clock.js
wallpaper/index.html  main.js  clock.js   (clock.js has the shared drawing code)
```
