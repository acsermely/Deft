# Writing an app

A Barebone app is a web app. There are two ways to make one:

- **A website.** Host it anywhere on `https`, give it a standard web app manifest, and add a `barebone` member that lists the phone features it wants. Anyone with Barebone installs it from its address. The samples in `samples/` are made this way; `samples/files` is a small one. `samples/store` lists the others: `scripts/build-samples-site.ts` writes its `catalog.json` (name, `description` and icon from each sample's manifest) and each entry's Install button is an install link, `https://barebone.dev/i#src=<address>`, which opens the launcher's install sheet. With the `apps.web` capability it asks which of its apps are installed (`apps.webInstalled`) and shows Open for those, a plain link to the app's address that opens the installed app.
- **An app made with the agent.** The hosted Agent writes a folder of plain web files on the phone, with a Barebone manifest, and the launcher serves it. You can edit those folders by hand too.

Both use the same bridge, capabilities and grants.

## A website

Barebone reads the standard web app manifest (`name`, `short_name`, `icons`, `start_url`, `scope`, `theme_color`, `background_color`, `display`), linked from every page with `<link rel="manifest" href="manifest.json">`. To use phone features, add a `barebone` member:

```json
{
  "name": "Notes",
  "start_url": "/",
  "scope": "/",
  "display": "standalone",
  "icons": [{ "src": "/icon-192.png", "sizes": "192x192", "type": "image/png" }],
  "barebone": {
    "capabilities": [
      { "id": "contacts.read", "reason": "Pick who to share a note with" },
      { "id": "background", "reason": "Sync notes while the app is closed" },
      { "id": "share.receive", "reason": "Save pictures shared from other apps" }
    ],
    "triggers": [{ "type": "push" }, { "type": "periodic", "every": "1h" }],
    "background": { "page": "./background.html" },
    "handles": { "mimeTypes": ["image/*"] }
  }
}
```

- `capabilities`: what the site wants to do, each with an `id` and a `reason` (10 to 140 characters) the user reads. A capability this build does not have, or one without such a reason, stops the install; after an update to the manifest such an entry is ignored.
- `triggers` wake the site while it is closed. Each entry is `{ "type": ... }` with one of `alarms`, `notifications.action`, `boot`, `network`, `charging`, `push`, `sync`, `sms`, `calls`, `geofence`, `notification`, `screening`, or `{ "type": "periodic", "every": "1h" }` (`every` in minutes, or `"30m"`, `"2h"`, `"1d"`; 15 minutes to 7 days; one periodic entry). An entry Barebone does not know is ignored. A trigger runs only when the site also declares the `background` capability and the user granted it: it asks the first time the open site calls `background.done`, or the user turns it on in Settings, on the app's page.
- `background.page` is the page a run loads, on the site's own origin (default: `start_url`). It loads hidden, with the bridge and the theme like the app window, gets the `background.trigger` event, and should call `background.done` when finished; it is stopped after 30 seconds either way.
- `handles` takes `mimeTypes` and `schemes`: the site shows up in Android's "Open with" and share lists. Files arrive in its share inbox (they need `share.receive`).
- A site that wants a card above the home list calls `widgets.update`. There is no widget page: a `widget` entry in `barebone` is ignored.

The user approves the declared capabilities on the install sheet, all at once (each ticked, with your reason), and Android asks for their permissions right after. Anything added to the manifest later is asked the first time the site uses it, even on page load: one consent sheet, followed straight away by Android's permission dialog. One unticked at install, or answered **Not now**, is asked again only after a tap in the app. Camera, microphone, location, protected media and MIDI need no entry: the site uses the usual browser APIs, and Barebone shows its own consent sheet the first time. Barebone checks the manifest again each time the app opens; a capability you add asks at its first use, and one you remove loses its grant.

Barebone adds the bridge client (`window.barebone`) and the theme variables (`--bb-*`) to every page of the site's origin. The `/_barebone/v1/` runtime modules and stylesheets are not added: to use them, as the samples do, copy them into the site with `bun scripts/web-runtime.ts <site-folder>`, which writes `<site-folder>/_barebone/v1/`. Host the site at the root of its origin so `/_barebone/v1/` resolves.

### Sharing a site

Send the site's address, or an install link that takes it after `#`, URL-encoded, so barebone.dev never receives it:

```html
<a href="https://barebone.dev/i#src=https%3A%2F%2Fnotes.example.com%2F">Install in Barebone</a>
```

If Barebone is on the phone, the link opens its install sheet. Tapped in a browser or another app's link, installing then opens the new app; tapped inside an installed site, such as a store, it leaves the user in that site. Without Barebone, barebone.dev shows a preview (read from the site's `manifest.json`) and how to install it on the visitor's platform: the Barebone download and an **Install** button on Android, Mac and Linux, and the steps for Add to Home Screen on iPhone and iPad, where Barebone does not run. Windows is not supported yet, so there it only offers the site in the browser. The same link works as `barebone://install?src=…`. Barebone installs only from public `https` addresses. A store is just a page of these links.

Outside Barebone the site runs as an ordinary web app without the bridge, so give it a web manifest and its own service worker to work offline, and offer a fallback for the bridge features.

In a desktop browser there is no bridge, so bridge calls fail with `bridge_not_ready`. Check `inLauncher()` from `bridge.js` and offer a web fallback. Inside Barebone, `supports(id)` after `ready()` says whether this platform has a feature; `has(prefix)` is true only for what is already granted, so do not hide a feature behind it, or the user is never asked.

## An app made with the agent

The agent keeps each app in its own folder on the phone, served from `https://<id>.app.barebone.internal` with the `/_barebone/v1/` runtime. Its manifest is a Barebone manifest:

```json
{
  "barebone": 1,
  "id": "clock",
  "name": "Clock",
  "version": "1.0.0",
  "start_url": "./index.html",
  "capabilities": [
    { "id": "alarms", "reason": "Schedule reminders that fire when the app is closed" },
    { "id": "notifications.post", "reason": "Show a notification when a reminder fires" }
  ]
}
```

| Field | What it is |
| --- | --- |
| `barebone` | Always `1`. |
| `id` | A short name: lowercase letters, digits and `-`, 2 to 40 characters. |
| `name` | What the home screen shows, up to 30 characters. |
| `version` | `1.2.3` style. |
| `start_url` | The page that opens first, usually `./index.html`. |
| `capabilities` | As for a website: an `id` and a `reason` for each. |
| `profile` | Always `myapp` (the default). |

Optional extras, each needing its own capability where it gives the app more power:

| Field | What it adds |
| --- | --- |
| `background` | A module that runs when something happens while the app is closed, such as a due alarm, with the triggers that start it. |
| `shortcuts` | Up to 8 entries in the icon's long-press menu. |
| `handles` | File types, link schemes and https origins the app can open from other apps. |
| `wallpaper` | A live wallpaper page. |
| `keyboard` | A keyboard page (with the `android.ime` capability). |
| `widget` | A widget page. It is kept, but the home screen does not show it; use `widgets.update` for a card. |
| `passkeys` | Websites the app may use passkeys for. |

The page has the launcher's content security policy: no inline script and no `eval`, but scripts, styles, fonts, images, media and frames may come from any `https:` origin, and `fetch` and `WebSocket` may reach any `https:`/`wss:` origin. Import libraries straight from a CDN with the version pinned in the URL (`https://esm.sh/three@0.160.0`); there is no package step and no import map.

To move an agent-made app to another phone or a computer, long-press it and tap **Share app** (also on its page in Settings). That makes a `.barebone` file, an ordinary ZIP of the app's files with `manifest.json` at its root, to send any way you like. Opening it installs the app after asking; on a phone, **Install from file** under Apps & permissions in Settings does the same, and so does sharing the file to Barebone, for file managers that do not know the type (Samsung's My Files). On Linux, `barebone export <name>` or **Export…** in the Barebone window makes the file. Saved data and permissions are not in it, and it is not signed, so open one only if you trust who sent it. If an app with the same id is already installed, you choose whether to replace it (the new version gets its saved data and permissions) or keep both.

To work on the files from a computer: `bun scripts/barebone-link.ts pull <id> <folder>` copies an app from a debug build on a connected phone, and `push <id> <folder>` copies it back. On the phone, exporting an agent-made app from its page in Settings copies an app to `Documents/barebone-export/<folder>`, and folders in `Documents/myapps` can be picked from the agent's **+**. To publish one as a website, give it a web app manifest with a `barebone` member, add the runtime with `bun scripts/web-runtime.ts <folder>`, and host it.

### Working offline

Offline mode is handled by a service worker: a `sw.js` of the app's own, registered with `navigator.serviceWorker.register('./sw.js')`. A hosted website needs one to open without internet. An app made with the agent opens offline anyway, because its files are on the phone; it needs one only for what it loads from elsewhere, such as a CDN library. Fetch the app's own files network-first, or the app keeps showing old files after an edit. A worker to copy, and what to put in it: `skill/barebone-design/references/recipes/offline.md`.

### Checking it

The linter runs the same checks the phone runs when the agent applies a change. It reads both a Barebone manifest and a website's web app manifest (capabilities from its `barebone` member):

```bash
bun tools/barebone-lint/cli.js <app-folder>
```

It prints `file:line:column severity rule message` and exits with an error if anything must be fixed. Every rule is explained in [lint.md](../skill/barebone-design/references/lint.md).

## Building with a coding agent

A coding agent (Claude Code, Codex, Cursor and others) can build a website for you from the `barebone-app` Agent Skill, which holds this guide, the bridge reference and the design system, and a linter. Install it into Claude Code with:

```sh
mkdir -p ~/.claude/skills && curl -fsSL https://barebone.dev/skill/barebone-app.tar.gz | tar xz -C ~/.claude/skills
```

Other agents can read the same files from `https://barebone.dev/skill/barebone-app/`. The index for agents is `https://barebone.dev/llms.txt`. The skill is built from this repository by `scripts/build-app-skill.ts`.

## Capabilities

A capability is one kind of access, such as reading contacts or opening files. Ask only for what the app uses. The full list, with every method and its arguments, is the bridge reference: [js-bridge.md](../android/app/src/main/assets/agent/skills/js-bridge.md). It is generated from the catalogs of the bridge modules in this build (`android/bridge/<module>/catalog.json`, the modules listed in `android/app/bridge/modules.txt`). The catalog lists every argument each method takes and every field each event carries: the launcher refuses any other argument, an event has no other field, and the linter flags both in your code. Names under `android.` are Android-only.

Roughly, there are capabilities for people (contacts), messages and calls, files and media, calendar, alarms and notifications, opening other apps, device features (sensors, torch, haptics, clipboard, keys in the phone's secure hardware, speech), radios (NFC, Bluetooth, USB, local network, Wi-Fi), the system (installed apps, accounts, sign-in, passkeys, push, usage stats, accessibility, the keyboard), and running in the background.

`apps.develop` lets an installed web app (such as the hosted agent) build the agent-made apps on the phone: `develop.list`, `create`, `import` (a folder from Documents/myapps, after `allowImport` turns on All files access), `files`, `read`, `grep`, `glob`, then `write`, `edit` and `delete` into a staging copy, `apply` (make the staged version live) and `open` (start the live app, from a tap). Linting, previewing and undoing are up to the app that builds. Applying asks the user only when the change adds a capability, and it grants the app nothing. See `develop` in the bridge reference.

Location, camera and microphone are capabilities too, but your code uses the normal web APIs for them: `navigator.geolocation` and `navigator.mediaDevices.getUserMedia`.

The network needs no capability: `fetch` works as in any page, and the bridge's `net.fetch` reads any public `https` URL without CORS limits. `net.local` reaches devices on the Wi-Fi, `net.sockets` opens raw sockets to the internet, and `wasm` lets an app made with the agent run WebAssembly.

## Calling the bridge

```js
import { ready, call, on, supports, capabilities } from '/_barebone/v1/bridge.js';

await ready();
const people = await call('contacts.list', { limit: 50 });
const stop = on('alarms.fired', (alarm) => { /* ... */ });
if (supports('ble.central')) { /* this build has Bluetooth LE */ }
const caps = await capabilities(); // [{ id, state: 'granted' | 'prompt' | 'denied' | 'undeclared' }]
```

Every call returns a promise. When it fails, the error's `name` says what kind of failure it is and `code` gives the detail; check those, not the message:

| `name` | `code` | Meaning |
| --- | --- | --- |
| `NotAllowedError` | `not_granted` | The manifest doesn't declare it, or the user didn't allow it. |
| `NotAllowedError` | `denied` | The user said no on the launcher's confirm sheet. |
| `NotAllowedError` | `os_permission_missing`, `role_missing` | Android hasn't given the launcher the permission or role yet. |
| `NotAllowedError` | `needs_foreground` | Only works while the app is on screen. |
| `InvalidArgumentError` | `invalid_args` | The arguments are wrong: a required one is missing, one is too long, or the method doesn't take it. The message names the argument and the ones the method accepts. |
| `AbortError` | `cancelled` | The user closed the picker or sheet. |
| `NotSupportedError` | `unsupported` | This build or this version of Android doesn't have it. |
| `UnavailableError` | `unavailable`, `in_use`, `network_error` | The hardware or service is off, missing or busy, or the app isn't on screen. Try again later. |
| `UnavailableError` | `bridge_not_ready` | The page isn't running inside Barebone, for example in a desktop browser. |
| `OperationError` | `failed`, `rate_limited` | It ran and failed. The message says why. |

Some calls, such as reading the clipboard or starting speech recognition, work only right after the user taps something in the app.

## The runtime

`/_barebone/v1/` is a small library. The launcher serves it to apps made with the agent; a website ships its own copy (`scripts/web-runtime.ts`). Use it instead of writing your own:

- `bridge.js`: the bridge.
- `core.js`, `dom.js`, `route.js`, `store.js`, `events.js`: reactive values, HTML templates, routing, saved state and event handling.
- `app.js`: dialogs, toasts, the back button, sharing.
- `motion.js`, `sheet.js`, `elements.js`: animations, bottom sheets, and ready-made elements such as icons and big numbers.
- `test.js`: `test()` and `assert` for unit tests in `*.test.js` files. The Agent runs them each time it checks an app, with a stand-in bridge.
- `base.css`, `tokens.css`, `components.css`, `theme.css`: the design system. Inside Barebone, `theme.css` follows the user's chosen colour and light or dark mode.

Link the stylesheets in this order, before your own:

```html
<link rel="stylesheet" href="/_barebone/v1/base.css" />
<link rel="stylesheet" href="/_barebone/v1/tokens.css" />
<link rel="stylesheet" href="/_barebone/v1/components.css" />
<link rel="stylesheet" href="/_barebone/v1/theme.css" />
<link rel="stylesheet" href="./app.css" />
```

Preload the modules your page loads, so they arrive in parallel instead of one level at a time. Every page that imports `motion.js` needs its chain too:

```html
<link rel="modulepreload" href="/_barebone/v1/motion.js" />
<link rel="modulepreload" href="/_barebone/v1/app.js" />
<link rel="modulepreload" href="/_barebone/v1/elements.js" />
<link rel="modulepreload" href="/_barebone/v1/sheet.js" />
```

How to build screens with it (templates, components, colour, motion) is in [skill/barebone-design/SKILL.md](../skill/barebone-design/SKILL.md).
