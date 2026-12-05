# Recipe: the app outside Deft

Use when the app should also work in a desktop or phone browser, or when the user asks how to share or publish an app.

## Rule

- Build the app to be useful in a plain browser. Deft is the better version, not the only one.
- Branch once at startup on `inLauncher()`, or per feature on `has(prefix)`, both from `/_deft/v1/bridge.js`.
- Never call a bridge method without a guard or a `catch`. Outside Deft `call()` rejects with `bridge_not_ready`, and `on()` returns a no-op.
- A capability-only app (SMS inbox, call log, notification listener) has no useful browser version. Show an honest "Open in Deft" screen that says what the app needs. Never show a broken UI with empty lists.
- A browser runs the site with no bridge and no `network` limit. Deft still enforces `network` and grants, so keep the same origins in both.

```js
import { inLauncher, has, call } from '/_deft/v1/bridge.js';
if (!inLauncher()) showBrowserPath();          // whole page
if (has('contacts')) await call('contacts.list', { limit: 50 });   // one feature
```

## Fallbacks by capability

The family names are the `js-bridge/<file>` files (`skill.read name=js-bridge`).

| Family | Browser path |
| --- | --- |
| contacts (`people`) | Manual entry in `<input>`s. Optional Contact Picker: `if ('contacts' in navigator) await navigator.contacts.select(['name', 'tel', 'email'])`, Chromium on Android only. |
| files (`storage`) | `<input type="file">`. Use `showOpenFilePicker()` when `'showOpenFilePicker' in window`. Save with `<a download>` on a Blob URL. Keep app data in `store()` or IndexedDB. |
| notifications.post (`calendar-alerts`) | `Notification.requestPermission()` from a tap, then `new Notification(title, { body })`. Feature-detect `'Notification' in window`. Works only while the page is open. |
| sms.*, calls.place (`people`) | `<a href="sms:NUMBER?body=TEXT">` and `<a href="tel:NUMBER">`. The phone's own app opens; the page cannot send or read. |
| share (`share()` from `/_deft/v1/app.js`) | `share({ url, title })`. Uses Web Share, else copies the link. Same call in both places. |
| intents.open (`intents`) | Plain `<a href target="_blank" rel="noopener">` for http, mailto, geo, tel and sms links. |
| location, camera, microphone (`device`) | Same standard APIs in both: `navigator.geolocation`, `getUserMedia`. Nothing to branch on. |
| net.fetch (`connectivity`) | Plain `fetch()` works only where the server sends CORS headers. Otherwise show "This needs Deft" for that feature. |
| clipboard.read (`device`) | `navigator.clipboard.readText()` after a tap; `writeText()` to copy. Feature-detect, else show a text field. |
| haptics (`device`) | `navigator.vibrate?.(10)` after a feature check, or skip. `haptic()` from `/_deft/v1/` is silent outside Deft. |
| alarms, widgets, background, wallpaper, ime, media.session (`calendar-alerts`, `background`) | Deft only. Hide the feature in a browser or say it needs Deft. |

## Only inside Deft

- Dependency `as` aliases: a bare import (`import * as THREE from 'three'`) resolves only through Deft's import map. Import the full CDN URL in app code so it works in both (see `skill.read name=cdn`). Libraries whose addons import bare `'three'` need the alias, so such an app works fully only inside Deft.
- Asset packs under `/_deft/packs/`: a site has no such path. Ship the files in the site folder, or hide the feature in a browser.
- Widgets, tools and background runs: Deft only.

## Wide screens

Templates are phone-first. There is no breakpoint token, so the `56rem` below is the one literal. Use the width hooks (`--deft-measure` default 40rem for `.deft-center`, `--deft-side` default 14rem and `--deft-min` for `.deft-sidebar`) instead of fixed widths. In `app.css`, inside `@layer deft.components`:

```css
@layer deft.components {
  @media (min-width: 56rem) {
    .deft-center { --deft-measure: 44rem; }
    .panes { --deft-side: 22rem; --deft-min: 28rem; }   /* on list-detail's .deft-sidebar */
  }
}
```

A single-column screen stays a centred measure. A list-detail screen puts `panes` on its `.deft-sidebar` and gets two panes side by side.

## Sharing the app

The agent cannot publish a site or run these steps. Explain them and let the user do them:

1. In the Deft dashboard, open the app and tap **Export folder**. It writes `Documents/deft-export/<slug>` on the phone. Copy that folder to a computer.
2. On the computer, in a Deft checkout: `bun scripts/deft.ts site <folder> build/<slug>-site [--key secrets/author.key]`. `--key` signs the site; keep the key, because signed updates must use it.
3. Host the output folder at the root of its own origin, such as `https://notes.example.com/`. Any static host works. Check it with `bun scripts/deft.ts verify https://notes.example.com/`.
4. Send `https://deft.fyi/i#src=https%3A%2F%2Fnotes.example.com%2F` (the site URL, URL-encoded, after `#`). With Deft on the phone, the link opens the install sheet. Without it, deft.fyi shows a preview with a Get Deft button.
