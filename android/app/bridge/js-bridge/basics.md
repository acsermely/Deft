# JS bridge: basics, errors, events

App code uses `call()` from `/_deft/v1/bridge.js`:

```js
import { ready, call, on, has, supports, capabilities } from '/_deft/v1/bridge.js';

await ready();
await call('contacts.list', { limit: 50 });
const off = on('alarms.fired', (payload) => {});
off();
if (has('contacts')) { /* some contacts.* method is allowed */ }
```

`supports(id)` is true when this build, on this platform, has the capability, method or event `id` (`supports('ble.central')`, `supports('android.sms.send')`); it is false before `ready`. It says nothing about grants. `await capabilities()` lists the build's capabilities as `{id, state}`, with `state` one of `granted`, `prompt` (declared and not refused: a call may ask), `denied` or `undeclared`. Names under `android.` exist only on Android; the rest are meant to be the same on every platform. Every catalog entry lists the platforms it exists on in `platforms`.

`has(prefix)` is true when a granted method equals `prefix` or starts with `prefix.` (`has('contacts')`, `has('contacts.list')`). It takes method names, not capability ids: `has('contacts.read')` is always false.

`call(method, args)` returns a Promise. The method must be granted (see `bridge-catalog.json`). The host sends the allowed method list in `ready`. Events need the matching capability (`alarms.fired` needs `alarms`).

Raw `window.deftBridge` is injected by the launcher at document start. Await `ready` (do not poll). In a normal browser the object is missing. For the browser fallback of each feature, read `skill.read name=deft-design/references/recipes/web.md`.

```
if (!window.deftBridge) { /* Open in Deft */ }
await deftBridge.ready
await deftBridge.invoke('contacts.list', { limit: 50 })
const off = deftBridge.subscribe('alarms.fired', (payload) => {})
off()
```

**Web APIs, not bridge:** `location` → `navigator.geolocation` (indoors GPS can be tens of metres off: use `coords.accuracy`, and do not count small moves as distance); origin storage is always on; `camera` / `microphone` → `getUserMedia`. There is no `geolocation.*` bridge method. `location.watchBackground` (under `location`) reports fixes after the user leaves the app, but only while the app holds a location foreground session (`foreground.start` with type `location`). Web Notification API is denied; use `notifications.post` (`notifications.post`).
`location.background` adds geofences that wake the app (`skill.read name=js-bridge/background`).

**Bridge capability ids:** `contacts.read`, `contacts.write`, `files.pick`, `files.read`, `files.write`, `calendar.read`, `calendar.write`, `alarms`, `notifications.post`, `android.intents.open`, `android.intents.start`, `share.receive`, `nfc.read`, `nfc.write`, `nfc.tech`, `nfc.hce`, `usb`, `android.bluetooth.serial`, `ble.central`, `ble.peripheral`, `apps.list`, `clipboard.watch`, `android.accounts.read`, `android.role.browser`, `android.role.assistant`, `android.wallpaper`, `haptics`, `display`, `torch`, `pip`, `sensors`, `system.stats`, `keystore`, `audio.control`, `dnd`, `speech.tts`, `speech.recognize`, `android.tiles`, `widgets`, `clipboard.read`, `media.drm`, `midi`, `payments.request`, `net.local`, `wifi.scan`, `wifi.control`, `apps.launch`, `auth.session`, `passkeys`, `background`, `foreground`, `media.session`, `push`, `android.accounts.own`, `device.id`, `net.sockets`, `net.open`, `net.user`, `wasm`, `storage.large`, `web.embed`.
`android.sms.read`, `android.sms.write`, `android.sms.send`, `android.calls.place`, `android.calls.control`, `android.calls.block`, `android.telephony.ussd`, `android.calllog.read`, `android.calllog.write`, `android.calls.screen`, `media.read`, `android.usage.read`, `android.notifications.listen`, `android.a11y`, `location.background`, `android.nfc.payment`, `android.admin`, `android.ime`.

Grants come from the consent screen; there is no separate first-use prompt. Some calls, such as `clipboard.read` and `speech.recognize`, work only within a few seconds of a genuine tap (scrolls, long-presses and pinches are not taps), and calls from timers, radio events or loops do not get that window. Check the method's own notes in its group file.
call `android.sms.send`, `android.sms.sendMms` and `android.calls.place` directly from a tap handler (the user's Send or Call button): a call within 5 seconds of a genuine tap goes straight out, one per tap. Calls from timers, radio events or loops show a launcher confirmation every time.

**Standard ids:** `location`, `camera`, `microphone`.

Only one web app at a time can hold the `sms` or `calls` groups; Deft must be the default SMS app / default dialer for those roles.
OS permission dialogs still appear. GATT clients may overlap. Scan, advertise, GATT server, and bonding are one web app at a time (`in_use`).

Agent tools `files.*`, `alarms.schedule`, and `notifications.post` act on **launcher config / my-app source**. In app JS, phone files are `call('files.listDir', …)`.

**Binary.** Bytes go in and come out as `Uint8Array` (an `ArrayBuffer` or any typed array is accepted as an argument). Fields of type `bytes` in the shapes are these; there is no base64 on the bridge. `new TextEncoder().encode(text)` and `new TextDecoder().decode(bytes)` turn text into bytes and back; `new Blob([bytes], {type})` makes a file of them.

**Error shape.** A failed `call()` rejects with a JS `Error`. `err.name` is the kind of failure, one of a fixed set that is the same on every platform; `err.code` is the detail; `err.message` is the host's text (show it, never parse it):

```js
try { await call('sensors.stepsToday'); }
catch (err) {
  if (err.name === 'NotAllowedError' && err.code === 'os_permission_missing') { /* "Open the app to allow activity access" */ }
  else if (err.name === 'UnavailableError') { /* the hardware or service is off or missing: show err.message */ }
}
```

Names and their codes:
- `NotSupportedError`: `unsupported` (unknown method, not in this build, or needs a newer Android).
- `NotAllowedError`: `not_granted` (method or origin not allowed; also sent by the page itself when the method is not in the granted list), `denied` (the user said no on the launcher's confirm sheet), `os_permission_missing`, `role_missing`, `origin_mismatch`, `needs_foreground` (background runs and widgets only).
- `UnavailableError`: `unavailable` (the hardware or service is off, missing or not ready, no app can handle it, or the method needs the app on screen and it is not: message `The app is not on screen …`; on screen means open or shown in the agent's Preview; `apps.verify` is not. Window-wide controls (orientation, picture-in-picture, secure, overlays, `foreground.start`) need the open app), `in_use`, `network_error`, `bridge_not_ready`.
- `InvalidArgumentError`: `invalid_args`.
- `AbortError`: `cancelled` (the user closed a picker or sheet).
- `OperationError`: `failed` (the operation ran and failed, e.g. `as: 'json'` on invalid JSON, a write or a connect), `rate_limited`, and any other code.

Outside the launcher (plain browser) `call()` rejects with `UnavailableError` / `bridge_not_ready` and the message `Open in Deft`. An HTTP error status from `net.fetch` is not an error: it resolves with `status`. `in_use` is generic (no other-app identity). `ble.state` includes `radioOwner: true` only for the locking origin. `android.ble.bonded` is the full adapter list only for the radio owner; other apps see only MACs they already connected. `android.ble.createBond` / `android.ble.removeBond` require the radio lock or a GATT claim on that MAC.

## subscribe

`contacts.changed`, `alarms.fired`, `notifications.action`, `share.received`, `share.viewReceived`, `nfc.tag`, `nfc.hceCommand`, `nfc.hceDeactivated`, `usb.disconnected`, `android.bluetooth.serial.data`, `android.bluetooth.serial.connection`, `ble.scanResult`, `ble.connection`, `ble.characteristic`, `ble.mtu`, `android.ble.phy`, `ble.adapter`, `android.ble.bond`, `ble.advertise`, `ble.serverConnection`, `ble.serverService`, `ble.serverReadRequest`, `ble.serverWriteRequest`, `ble.serverSubscription`, `ble.serverExecuteWrite`, `ble.serverMtu`, `clipboard.changed`, `location.fix`, `android.role.assistant.invoked`, `android.wallpaper.touch`, `android.wallpaper.offsets`, `pip.changed`, `sensors.reading`, `speech.done`, `speech.error`, `speech.partial`, `android.tiles.clicked`, `net.found`, `net.lost`, `net.data`, `net.closed`, `background.trigger`, `foreground.stopped`, `media.action`, `push.message`, `push.endpointChanged`, `push.unregistered`. Bluetooth payloads: `skill.read name=js-bridge/connectivity`.
`android.sms.received`, `android.sms.mmsReceived`, `android.sms.composeRequested`, `android.calls.incoming`, `android.calls.state` `{state}`, `android.calls.ended`, `android.calls.screening`, `android.notifications.posted`, `android.notifications.removed`, `android.a11y.event`, `location.geofence`, `android.nfc.payment.command`, `android.nfc.payment.deactivated`, `android.ime.start`, `android.ime.finish`.

Optional: `window.__deftOnBack` returning true if you handled system back (close a sheet).

Examples: HTML-only app → `"capabilities": []`. GPS compass → `"capabilities": [{ "id": "location", "reason": "Show heading on the map" }]` and `navigator.geolocation`. Reminders → `alarms` plus `notifications.post`, then `alarms.schedule` / `notifications.post`.
