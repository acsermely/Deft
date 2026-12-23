---
name: barebone-app
description: Build or change a web app or website meant to run in Barebone, the Android, Linux or Mac launcher that gives web apps native device access (contacts, calendar, files, notifications, Bluetooth, NFC, sensors and more). Use when the user wants a site with a `barebone` member in its web app manifest, uses `window.barebone`, `/_barebone/v1`, or the install link `barebone.dev/i`.
---

# Building a Barebone website

`<skill>` is the folder that holds this SKILL.md.

Barebone is a stock-Android HOME launcher (also for Linux and Mac) that runs web apps as first-class apps. A website is installed from its address: host it on `https` and anyone with Barebone installs it from the link. The launcher holds the OS permissions and a site gets each capability after consent; camera, microphone and location are plain browser APIs.

## Workflow

**(a) Write the site.** Add a W3C `manifest.json` at the site root, linked from every page with `<link rel="manifest" href="manifest.json">`:

```json
{
  "name": "Notes",
  "start_url": "/",
  "scope": "/",
  "display": "standalone",
  "icons": [{ "src": "/icon-192.png", "sizes": "192x192", "type": "image/png" }],
  "barebone": {
    "capabilities": [{ "id": "contacts.read", "reason": "Pick who to share a note with" }]
  }
}
```

Each capability needs an `id` from `references/js-bridge.md` and a `reason` of 10 to 140 characters. List only what the code calls.

**(b) Add the runtime.** `node <skill>/scripts/add-runtime.mjs <site-folder>` (`bun` works too) copies `/_barebone/v1/` into the site. Host the site at the root of its origin so that path resolves.

**(c) Read the bridge reference.** Start at `references/js-bridge.md` and read only the file it names. Never guess a method, argument or capability id.

**(d) UI.** Read `references/barebone-design/index.md` and start from a template in `references/barebone-design/templates/`.

**(e) Offline.** Give the site a service worker: copy `sw.js` from `references/barebone-design/references/recipes/offline.md`. Without one the site does not open offline.

**(f) Browser fallback.** Outside Barebone there is no bridge. Branch on `inLauncher()` and offer a web version (`references/barebone-design/references/recipes/web.md`).

**(g) Lint.** `node <skill>/scripts/lint.mjs <site-folder>` exits 1 on any error. Fix every error, then the warnings. Rules: `references/barebone-design/references/lint.md`.

**(h) Host and share.** Host the folder on an https origin. Share the install link, with the address URL-encoded after `#src=`: `https://barebone.dev/i#src=https%3A%2F%2Fnotes.example.com%2F`.

## Calling the bridge

Use the runtime's bridge client (raw `window.barebone` gets lint warning FL200).

```js
import { ready, call, on, supports } from '/_barebone/v1/bridge.js';
await ready();
const people = await call('contacts.list', { limit: 50 });
const off = on('alarms.fired', (alarm) => {});
```

Without the runtime, Barebone still injects `window.barebone`: `await barebone.ready`, then `barebone.invoke(method, args)`. Failed calls reject with a `name` and a `code`; check those, not the message (`references/js-bridge/basics.md`).

- Check `supports(id)` after `ready()`, never `has(prefix)` (it reports only grants, so the user is never asked). Mac and Linux lack some Android-only ids: the install still accepts them, and the call fails with `unsupported`; see Platforms in `references/js-bridge.md`.

## Phone-only features

A website cannot provide a live wallpaper (`wallpaper`), a keyboard page (`keyboard`) or passkey relying-party ids (`passkeys`): the launcher reads those members only from an agent-made app's manifest, and lint warns about them in a website's `barebone` member (FL705). A website's background run uses `barebone.triggers` and `barebone.background.page` (`references/writing-apps.md`), not the `background.module` form in `references/js-bridge/background.md`. Background runs are Android only.

## Hosted website versus agent-made app

Some references also serve an on-phone Agent. Where they say "my-app", "canvas" or show `"barebone": 1`, that is for apps made on the phone; a website uses its own origin and Content-Security-Policy and the W3C manifest.

## Which reference answers what

- `references/writing-apps.md`: the guide to manifests, capabilities, triggers, sharing and offline use.
- `references/js-bridge.md` and `references/js-bridge/*.md`: capabilities, methods, events and errors, with the Platforms section.
- `references/runtime.md`: the runtime modules. `references/cdn.md`: libraries from CDNs. `references/bridge-catalog.json`: the catalog as data.
- `references/barebone-design/`: the design system. Paths in its `index.md` are relative to that folder.

**Testing.** A desktop browser runs the site without the bridge, so check layout and fallbacks there. Bridge calls need Barebone on a device; say in your reply what you could not test on one.
