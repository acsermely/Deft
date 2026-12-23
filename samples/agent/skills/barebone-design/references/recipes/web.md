# Recipe: the app outside Barebone

Use when the app should also work in a desktop or phone browser, or when the user asks how to share or publish an app.

## Rule

- Build the app to be useful in a plain browser. Barebone is the better version, not the only one.
- Branch once at startup on `inLauncher()`, or per feature on `supports(id)` (after `await ready()`), both from `/_barebone/v1/bridge.js`. Do not branch on `has()`: it reports only what is granted now, so a feature it hides is never asked for.
- Never call a bridge method without a guard or a `catch`. Outside Barebone `call()` rejects with `bridge_not_ready`, and `on()` returns a no-op.
- A capability-only app (a live wallpaper, a background watcher) has no useful browser version. Show an honest "Open in Barebone" screen that says what the app needs. Never show a broken UI with empty lists.
- A browser runs the site with no bridge. Barebone adds the bridge and its grants; plain `fetch()` and CDN imports work the same in both.

```js
import { inLauncher, ready, supports, call } from '/_barebone/v1/bridge.js';
if (!inLauncher()) showBrowserPath();          // whole page
await ready();                                 // only inside Barebone
if (supports('contacts.list')) await call('contacts.list', { limit: 50 });   // one feature: the first call asks for the grant
```

## Fallbacks by capability

The family names are the `js-bridge/<file>` files (`docs_read path=js-bridge`).

| Family | Browser path |
| --- | --- |
| contacts (`people`) | Manual entry in `<input>`s. Optional Contact Picker: `if ('contacts' in navigator) await navigator.contacts.select(['name', 'tel', 'email'])`, Chromium on Android only. |
| files (`storage`) | `<input type="file">`. Use `showOpenFilePicker()` when `'showOpenFilePicker' in window`. Save with `<a download>` on a Blob URL. Keep app data in `store()` or IndexedDB. |
| notifications.post (`calendar-alerts`) | `Notification.requestPermission()` from a tap, then `new Notification(title, { body })`. Feature-detect `'Notification' in window`. Works only while the page is open. |
| `tel:` and `sms:` links (`intents`) | `<a href="sms:NUMBER?body=TEXT">` and `<a href="tel:NUMBER">`. The phone's own app opens; the page cannot send or read. |
| share (`share()` from `/_barebone/v1/app.js`) | `share({ url, title })`. Uses Web Share, else copies the link. Same call in both places. |
| android.intents.open (`intents`) | Plain `<a href target="_blank" rel="noopener">` for http, mailto, geo, tel and sms links. |
| location, camera, microphone (`device`) | Same standard APIs in both: `navigator.geolocation`, `getUserMedia`. Nothing to branch on. |
| net.fetch (`connectivity`) | Plain `fetch()` works only where the server sends CORS headers. Otherwise show "This needs Barebone" for that feature. |
| clipboard.read (`device`) | `navigator.clipboard.readText()` after a tap; `writeText()` to copy. Feature-detect, else show a text field. |
| haptics (`device`) | `navigator.vibrate?.(10)` after a feature check, or skip. `haptic()` from `/_barebone/v1/` is silent outside Barebone. |
| alarms, widgets, background, wallpaper, media.session (`calendar-alerts`, `background`) | Barebone only. Hide the feature in a browser or say it needs Barebone. |

## Only inside Barebone

- Widgets, tools and background runs: Barebone only.

## Wide screens

Templates are phone-first. There is no breakpoint token, so the `56rem` below is the one literal. Use the width hooks (`--bb-measure` default 40rem for `.bb-center`, `--bb-side` default 14rem and `--bb-min` for `.bb-sidebar`) instead of fixed widths. In `app.css`, inside `@layer bb.components`:

```css
@layer bb.components {
  @media (min-width: 56rem) {
    .bb-center { --bb-measure: 44rem; }
    .panes { --bb-side: 22rem; --bb-min: 28rem; }   /* on list-detail's .bb-sidebar */
  }
}
```

A single-column screen stays a centred measure. A list-detail screen puts `panes` on its `.bb-sidebar` and gets two panes side by side.

## Sharing the app

The agent cannot publish a site or run these steps. Explain them and let the user do them:

1. Get the app's folder onto a computer: with a debug build of Barebone, `bun scripts/barebone-link.ts pull <id> <folder>` copies it from the phone.
2. Give the folder a web app manifest: `name`, `start_url`, `display: "standalone"`, icons, and a `barebone` member that lists the capabilities with their reasons (`"barebone": { "capabilities": [ { "id": "sensors", "reason": "..." } ] }`). Link it from every page with `<link rel="manifest" href="manifest.json">`.
3. In a Barebone checkout, `bun scripts/web-runtime.ts <folder>` adds the `/_barebone/v1/` runtime the pages import.
4. Host the folder at the root of its own https origin, such as `https://notes.example.com/`. Any static host works.
5. Send the site address, or `https://barebone.dev/i#src=https%3A%2F%2Fnotes.example.com%2F` (the address URL-encoded after `#src=`). With Barebone on the phone the link opens the install sheet; without it barebone.dev shows a preview with a Get Barebone button.
