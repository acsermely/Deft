# Writing an app

A Deft app is a folder of plain web files: an `index.html`, your scripts and styles, and a `manifest.json` that says what the app is and what it needs. There is no build step and no package manager. Look at `samples/` for working examples; `samples/clock` is a small one.

## The manifest

A small one, from `samples/clock`:

```json
{
  "deft": 1,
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
| `deft` | Always `1`. |
| `id` | A short name: lowercase letters, digits and `-`, 2 to 40 characters. |
| `name` | What the home screen shows, up to 30 characters. |
| `version` | `1.2.3` style. Updates must not go backwards. |
| `start_url` | The page that opens first, usually `./index.html`. |
| `capabilities` | What the app wants to do, each with an `id` and a `reason` (10 to 140 characters) shown to the user. |
| `network` | Websites the app may fetch from, as `https://` origins. |
| `profile` | Always `myapp` (the default). |

Optional extras, each needing its own capability where it gives the app more power:

| Field | What it adds |
| --- | --- |
| `background` | A script that runs when something happens while the app is closed, such as a due alarm. |
| `shortcuts` | Up to 8 entries in the icon's long-press menu. |
| `handles` | File types and link types the app can open from other apps (`samples/gallery`). |
| `widget`, `android.wallpaper` | A widget page (kept, but the home screen does not show it; use `widgets.update` for a card) or a live wallpaper page. |
| `keyboard` | A keyboard page (Deft Full only, with the `android.ime` capability). |
| `dependencies` | Libraries from a CDN, each pinned to a hash so a changed file is refused (`samples/three-tps`). |
| `embeds` | Third-party sites the app may frame, such as a payment form. |
| `passkeys` | Websites the app may use passkeys for. |
| `assetPacks` | Large downloads, such as maps or models, checked against a hash. |
| `tools` | Functions the on-device agent may call in your app. |
| `license`, `source` | Shown to the user. |

## Capabilities

A capability is one kind of access, such as reading contacts or opening files. The user sees your reason for each one when they install the app, and can turn it off later. Ask only for what the app uses. The full list, with every method and its arguments, is the bridge reference: [js-bridge.md](../android/app/src/main/assets/agent/skills/js-bridge.md), generated from one catalog, merged from `android/app/bridge/bridge-catalog.json` and each bridge module's `android/bridge/<module>/catalog.json`. The catalog lists every argument each method takes and every field each event carries: the launcher refuses any other argument, an event has no other field, and the linter flags both in your code. It also lists, for every method and event, the platforms it exists on (today only Android). Names under `android.` are Android-only; the rest are meant to work the same wherever Deft runs.

Roughly, there are capabilities for people (contacts), files and media, calendar, alarms and notifications, opening other apps, device features (sensors, torch, haptics, clipboard, keys stored in the phone's secure hardware, speech), radios (NFC, Bluetooth, USB, local network, Wi-Fi), the system (installed apps, accounts, sign-in, passkeys, push), and running in the background.

Deft Full adds texts, calls and call history, notification access, accessibility, a keyboard, usage stats, device admin (screen lock only), tap to pay, reading the photo library, and geofences. The Google Play build refuses to install an app that declares any of these and tells the user it needs Deft Full, so declare them only in an app meant for Deft Full.

Location, camera and microphone are capabilities too, but your code uses the normal web APIs for them: `navigator.geolocation` and `navigator.mediaDevices.getUserMedia`.

## Calling the bridge

```js
import { ready, call, on, supports, capabilities } from '/_deft/v1/bridge.js';

await ready();
const people = await call('contacts.list', { limit: 50 });
const stop = on('alarms.fired', (alarm) => { /* ... */ });
if (supports('ble.central')) { /* this build and platform have Bluetooth LE */ }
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
| `UnavailableError` | `bridge_not_ready` | The page isn't running inside Deft, for example in a desktop browser. |
| `OperationError` | `failed`, `rate_limited` | It ran and failed. The message says why. |

Some calls, such as reading the clipboard or starting speech recognition, work only right after the user taps something in the app.

## The runtime

The launcher serves a small library at `/_deft/v1/` to every app made in Deft (installed websites get only the bridge client and the theme variables). Use it instead of writing your own:

- `bridge.js`: the bridge.
- `core.js`, `dom.js`, `route.js`, `store.js`, `events.js`: reactive values, HTML templates, routing, saved state and event handling.
- `app.js`: dialogs, toasts, the back button, sharing.
- `motion.js`, `sheet.js`, `elements.js`: animations, bottom sheets, and ready-made elements such as icons and big numbers.
- `test.js`: `test()` and `assert` for unit tests in `*.test.js` files. The on-device agent runs them with its `apps.test` tool, with a fake bridge and no network.
- `base.css`, `tokens.css`, `components.css`, `theme.css`: the design system. `theme.css` follows the user's chosen colour and light or dark mode.

Link the stylesheets in this order, before your own:

```html
<link rel="stylesheet" href="/_deft/v1/base.css" />
<link rel="stylesheet" href="/_deft/v1/tokens.css" />
<link rel="stylesheet" href="/_deft/v1/components.css" />
<link rel="stylesheet" href="/_deft/v1/theme.css" />
<link rel="stylesheet" href="./app.css" />
```

How to build screens with it (templates, components, colour, motion) is in [skill/deft-design/SKILL.md](../skill/deft-design/SKILL.md).

An app made in Deft may register a service worker (`navigator.serviceWorker.register('./sw.js')`); it is served from the app's own files. Fetch the app's own files network-first, or the app keeps showing old files after an edit.

## Checking your app

The linter runs the same checks as the phone does when it installs an app:

```bash
bun tools/deft-lint/cli.js samples/clock
```

It prints `file:line:column severity rule message` and exits with an error if anything must be fixed. Every rule is explained in [lint.md](../skill/deft-design/references/lint.md).

## A website as an app

Any `https` site installs as an app from its address, with no Deft files at all: Deft reads its standard web app manifest (`name`, `icons`, `start_url`, `scope`, `theme_color`, `background_color`, `display`) and runs it from its own origin. To use the bridge, add a `deft` member to that manifest:

```json
{
  "name": "Notes",
  "start_url": "/",
  "scope": "/",
  "icons": [{ "src": "/icon-192.png", "sizes": "192x192", "type": "image/png" }],
  "deft": {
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

- `triggers` wake the site while it is closed. Each entry is `{ "type": ... }` with one of `alarms`, `notifications.action`, `boot`, `network`, `charging`, `push`, `sync`, `sms`, `calls`, `geofence`, `notification`, `screening`, or `{ "type": "periodic", "every": "1h" }` (`every` in minutes, or `"30m"`, `"2h"`, `"1d"`; 15 minutes to 7 days; one periodic entry). An entry Deft does not know is ignored. A trigger runs only when the site also declares the `background` capability and the user granted it: it asks the first time the open site calls `background.done`, or the user turns it on in the dashboard.
- `background.page` is the page a run loads, on the site's own origin (default: `start_url`). It loads hidden, with the bridge and the theme like the app window, gets the `background.trigger` event, and should call `background.done` when finished; it is stopped after 30 seconds either way.
- `handles` takes the same `mimeTypes` and `schemes` as an app made in Deft: the site shows up in Android's "Open with" and share lists. Files arrive in its share inbox (they need `share.receive`).
- A `widget` member is kept with the app, but nothing shows it: the home screen is a native list. A site that wants a card there calls `widgets.update`.

Camera, microphone, location, protected media and MIDI need no entry: a website asks for them with the usual browser APIs, and Deft shows its own consent sheet the first time. Deft checks the manifest again each time the app opens; a capability you add asks for consent at its first use, and one you remove loses its grant.

## Getting it onto the phone

- **Ask the agent.** It writes the app on the phone and checks it as it goes.
- **Edit on your computer.** `bun scripts/deft-link.ts pull <id> <folder>` copies an app from the phone (play debug build only), and `push <id> <folder>` copies it back. In Deft Full, the dashboard's **Export folder** copies an app to `Documents/deft-export/<slug>` (this needs Android's All files access, which the button turns on for you) so you can copy it to a computer. To bring a folder back onto the phone, put it in `Documents/myapps` and pick it from the agent panel's **+**.
- **Share it as a site.** `bun scripts/deft.ts site <folder> <out>` builds a folder you can host on any static host. Add `--key <keyfile>` to sign it. Make a key once with `bun scripts/deft.ts keygen <keyfile>`, and keep it: signed updates must come from the same key. `bun scripts/deft.ts verify <folder or https URL>` checks a site.
- **Add it to the launcher itself.** Folders in `samples/` are built into the APK as read-only sample apps.

## Sharing with a link

Build the app as a site, check it, and host the output folder:

```bash
bun scripts/deft.ts keygen secrets/author.key                  # once, optional
bun scripts/deft.ts site my-app build/my-app-site --key secrets/author.key
bun scripts/deft.ts verify build/my-app-site
```

`site` copies the app, adds Deft's runtime under `/_deft/v1/` so the app also opens in a desktop browser, and writes `deft-package.json`, which lists every file with its sha256 and its size in bytes. Host the output at the **root** of its own origin, such as `https://notes.example.com/`, because the app loads the runtime from `/_deft/v1/`. Any static host works: Cloudflare Pages, GitHub Pages with a custom domain, or Netlify.

Deft's install link takes the site's address after `#`, URL-encoded, so deft.fyi never receives it:

```html
<a href="https://deft.fyi/i#src=https%3A%2F%2Fnotes.example.com%2F">Install in Deft</a>
```

Any page of the site works as the `src`; Deft uses the folder that page is in, with `.` and `..` segments resolved. Redirects must stay under that folder. A last path segment that contains a dot is read as a file name and dropped, so give a folder URL with a trailing `/` (`https://notes.example.com/v1.2/`, not `https://notes.example.com/v1.2`). If Deft is on the phone, tapping the link opens its install sheet. If not, deft.fyi shows a preview with a **Get Deft** button. The same link also works as `deft://install?src=…`.

Deft installs only over `https` from a public host, and only files listed in `deft-package.json`, each from the same origin and matching its listed hash and size. Files under `/_deft/` are never installed; Deft serves its own runtime.

An install has two steps. First Deft fetches only `deft-package.json`, `manifest.json` and the icon, and shows the install sheet: the host, the key's fingerprint (or "Not signed"), new app or update, the total size and file count, the capabilities with their reasons, and the network origins. Nothing large has been downloaded yet. When the user taps **Install**, Deft downloads the files to a staging folder with a progress bar, checks each one while it is written, lints the result, and only then swaps it into place. Lint errors stop the install and leave nothing behind. Installing grants nothing: capabilities are still allowed on the consent screen.

The listed sizes decide what fits. By default a normal app may be up to 200 MB in total (individual binary files up to 50 MB, text files up to 512 KB) and needs 256 MB of free space left over (an update also needs room for the copy already installed and its rollback copy). Deft reads `manifest.json` with the same parser the launcher uses and refuses the install, before the sheet, if it would not open the app; the `id` must be 2 to 40 characters of `a-z`, `0-9` and `-`. In the file list, a path may not be empty, and a file may not share its name with a folder (`a.js` and `a.js/b.png`). An app whose manifest declares `storage.large` may be bigger, up to 2 GB in total with files up to 200 MB, as far as free space allows; the sheet shows the size before anything downloads, so this works on the first install too. The icon is fetched before the user agrees, so the sheet shows an icon up to 2 MB; a bigger icon still installs, just not on the sheet.

To update, change the files, run `site` again into the same or a new folder, host it, and open the link again to tap **Update**. A signed app's updates must be signed with the same key. An unsigned app's updates must come from the same site (the same address and folder) as before, and once an app has been seen signed, unsigned updates are refused. Downgrades are refused.

Desktop browsers have no Deft bridge, so bridge calls fail with `bridge_not_ready`. Check for it and offer a web fallback. Dependency aliases (bare import names) only resolve inside Deft, so use full CDN URLs to work in both. Asset packs (`/_deft/packs/`) are only served inside Deft.

A store is just a page of these links.
