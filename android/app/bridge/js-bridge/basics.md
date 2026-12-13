# JS bridge: basics, errors, events

App code uses `call()` from `/_deft/v1/bridge.js`:

```js
import { ready, call, on, has } from '/_deft/v1/bridge.js';

await ready();
await call('contacts.list', { limit: 50 });
const off = on('alarms.fired', (payload) => {});
off();
if (has('contacts')) { /* some contacts.* method is allowed */ }
```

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

**Web APIs, not bridge:** `location` → `navigator.geolocation` (indoors GPS can be tens of metres off: use `coords.accuracy`, and do not count small moves as distance); origin storage is always on; `camera` / `microphone` → `getUserMedia`. There is no `geolocation.*` bridge method. `location.watchBackground` (under `location`) reports fixes after the user leaves the app, but only while the app holds a location foreground session (`fgs.start` with type `location`). Web Notification API is denied; use `notify.post` (`notifications.post`).
<!-- full -->
Full build only: `location.background` adds geofences that wake the app (`skill.read name=js-bridge/background`).
<!-- /full -->

**Bridge capability ids:** `contacts.read`, `contacts.write`, `files.pick`, `files.read`, `files.write`, `calendar.read`, `calendar.write`, `alarms`, `notifications.post`, `intents.open`, `intents.start`, `share.receive`, `nfc.read`, `nfc.write`, `nfc.tech`, `nfc.hce`, `usb`, `bluetooth.serial`, `bluetooth.ble.central`, `bluetooth.ble.peripheral`, `apps.list`, `clipboard.watch`, `accounts.read`, `role.browser`, `role.assistant`, `wallpaper`, `haptics`, `display`, `torch`, `pip`, `sensors`, `system.stats`, `keystore`, `audio.control`, `dnd`, `speech.tts`, `speech.recognize`, `tiles`, `widgets`, `clipboard.read`, `media.drm`, `midi`, `payments.request`, `net.local`, `wifi.scan`, `wifi.control`, `apps.launch`, `auth.session`, `webauthn`, `background`, `foreground`, `media.session`, `push`, `accounts.own`, `device.id`, `net.sockets`, `network.open`, `network.user`, `wasm`, `storage.large`, `web.embed`.
<!-- full -->
Full build only: `sms.read`, `sms.write`, `sms.send`, `calls.place`, `calls.control`, `calls.block`, `telephony.ussd`, `calllog.read`, `calllog.write`, `calls.screen`, `media.read`, `usage.read`, `notifications.listen`, `accessibility`, `location.background`, `nfc.hce.payment`, `device.admin`, `ime`.
<!-- /full -->

Grants come from the consent screen; there is no separate first-use prompt. Some calls, such as `clipboard.read` and `speech.recognize`, work only within a few seconds of a genuine tap (scrolls, long-presses and pinches are not taps), and calls from timers, radio events or loops do not get that window. Check the method's own notes in its group file.
<!-- full -->
Full build only: call `sms.send`, `sms.sendMms` and `telephony.call` directly from a tap handler (the user's Send or Call button): a call within 5 seconds of a genuine tap goes straight out, one per tap. Calls from timers, radio events or loops show a launcher confirmation every time.
<!-- /full -->

**Standard ids:** `location`, `camera`, `microphone`.

<!-- full -->
Only one web app at a time can hold the `sms` or `calls` groups (full build only); Deft must be the default SMS app / default dialer for those roles.
<!-- /full -->
OS permission dialogs still appear. GATT clients may overlap. Scan, advertise, GATT server, and bonding are one web app at a time (`in_use`).

Agent tools `files.*`, `alarms.schedule`, and `notify.post` act on **launcher config / my-app source**. In app JS, phone files are `call('files.listDir', …)`.

**Error shape.** A failed `call()` rejects with a JS `Error`: `err.message` is the host's text (e.g. `"Not granted"`) and `err.code` is one string. Catch it and read `err.code`, never parse the message:

```js
try { await call('sensors.stepsToday'); }
catch (err) { if (err.code === 'os_permission_missing') { /* show "Open the app to allow activity access" */ } }
```

Codes: `not_granted` (method or origin not allowed; also sent by the page itself when the method is not in the granted list), `unsupported` (unknown method, a response that cannot be used, e.g. `as: 'json'` on invalid JSON, or a method that needs the app on screen called from elsewhere: message `The app is not on screen …`. On screen means open or shown in the agent's Preview; `apps.verify` is not. Window-wide controls (orientation, picture-in-picture, secure, overlays, `fgs.start`) need the open app. Show `e.message` instead of a generic "not available"), `invalid_args`, `os_permission_missing`, `role_missing`, `origin_mismatch`, `cancelled`, `bridge_not_ready`, `in_use`, `rate_limited`, `network_error`, `needs_foreground` (background runs and widgets only). Outside the launcher (plain browser) `call()` rejects with `bridge_not_ready` and the message `Open in Deft`. An HTTP error status from `net.fetch` is not an error: it resolves with `status`. `in_use` is generic (no other-app identity). `bleState` includes `radioOwner: true` only for the locking origin. `bleBonded` is the full adapter list only for the radio owner; other apps see only MACs they already connected. `bleCreateBond` / `bleRemoveBond` require the radio lock or a GATT claim on that MAC.

## subscribe

`contacts.changed`, `alarms.fired`, `notify.action`, `intents.shareReceived`, `intents.viewReceived`, `nfc.tag`, `nfc.hceCommand`, `nfc.hceDeactivated`, `usb.disconnected`, `bluetooth.sppData`, `bluetooth.sppConnection`, `bluetooth.bleScanResult`, `bluetooth.bleConnection`, `bluetooth.bleCharacteristic`, `bluetooth.bleMtu`, `bluetooth.blePhy`, `bluetooth.bleAdapter`, `bluetooth.bleBond`, `bluetooth.bleAdvertise`, `bluetooth.bleServerConnection`, `bluetooth.bleServerService`, `bluetooth.bleServerReadRequest`, `bluetooth.bleServerWriteRequest`, `bluetooth.bleServerSubscription`, `bluetooth.bleServerExecuteWrite`, `bluetooth.bleServerMtu`, `clipboard.changed`, `location.fix`, `assist.invoked`, `wallpaper.touch`, `wallpaper.offsets`, `pip.changed`, `sensors.reading`, `speech.done`, `speech.error`, `speech.partial`, `tile.clicked`, `net.found`, `net.lost`, `net.data`, `net.closed`, `background.trigger`, `fgs.stopped`, `media.action`, `push.message`, `push.endpointChanged`, `push.unregistered`. Bluetooth payloads: `skill.read name=js-bridge/connectivity`.
<!-- full -->
Full build only: `sms.received`, `sms.mmsReceived`, `sms.composeRequested`, `telephony.incoming`, `telephony.state` `{state}`, `telephony.ended`, `calls.screening`, `notifications.posted`, `notifications.removed`, `a11y.event`, `location.geofence`, `nfc.paymentCommand`, `nfc.paymentDeactivated`, `ime.start`, `ime.finish`.
<!-- /full -->

Optional: `window.__deftOnBack` returning true if you handled system back (close a sheet).

Examples: HTML-only app → `"capabilities": []`. GPS compass → `"capabilities": [{ "id": "location", "reason": "Show heading on the map" }]` and `navigator.geolocation`. Reminders → `alarms` plus `notifications.post`, then `alarms.schedule` / `notify.post`.
