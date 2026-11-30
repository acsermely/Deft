# JS bridge: sensors, display, audio, keystore, speech, clipboard

<!-- generated:methods -->
Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.

- `location` (high): Browser geolocation. No bridge method.
- `camera` (high): getUserMedia camera. No bridge method.
- `microphone` (high): getUserMedia microphone. No bridge method.
- `haptics` (low): navigator.vibrate. No bridge method.
- `sensors` (medium): Motion and environment sensors while the app is open; daily step totals (stepsToday) any time.
  - `sensors.list` `{}` → `{type, name, vendor, maxRate, maxRange, resolution}[]`
  - `sensors.subscribe` `{type, rateHz?: number}` → `{id}`
  - `sensors.unsubscribe` `{id}`
  - `sensors.stepsToday` `{}` → `{today, days: {date, steps}[]}`
  - event `sensors.reading` `{id, type, values: number[], timestamp: number}`
- `system.stats` (low): Memory, thermal, battery, storage and CPU frequency figures of this phone.
  - `system.stats` `{}` → `{memory: {total, available, low}, thermal: {status, headroom}, battery: {level, charging, tempC, currentMa}, storage: {total, free}, cpuFreq?: number[]}`
- `display` (low): Keep screen on, orientation, print, hide from screenshots.
  - `display.keepScreenOn` `{on: boolean}`
  - `display.setOrientation` `{orientation}`
  - `display.print` `{title?}`
  - `display.secure` `{on: boolean}`
  - `display.hideOverlays` `{on: boolean}`
- `torch` (low): Camera flashlight while the app is open.
  - `torch.set` `{on: boolean, level?: number}` → `{on, level, maxLevel}`
  - `torch.state` `{}` → `{available, on, maxLevel}`
- `pip` (low): Picture-in-picture window.
  - `pip.enter` `{aspect?}`
  - `pip.setAuto` `{on: boolean, aspect?}`
  - event `pip.changed` `{inPip: boolean}`
- `audio.control` (medium): Volumes, ringer mode and speaker or earpiece routing while the app is open.
  - `audio.getVolumes` `{}` → `{music: {value, max}, ring: {value, max}, alarm: {value, max}, notification: {value, max}, voiceCall: {value, max}}`
  - `audio.setVolume` `{stream, value: number}` → `{value, max}`
  - `audio.getRingerMode` `{}` → `{mode}`
  - `audio.setRingerMode` `{mode}` → `{mode}`
  - `audio.devices` `{}` → `{id, type, name}[]`
  - `audio.route` `{target}` → `{target}`
- `dnd` (high): Do Not Disturb on or off and whether it is on, while the app is open.
  - `dnd.state` `{}` → `{filter, accessGranted}`
  - `dnd.set` `{filter}` → `{filter}`
  - `dnd.requestAccess` `{}` → `{accessGranted}`
- `keystore` (medium): Keys that stay on this phone, optionally locked by fingerprint or face, while the app is open.
  - `keystore.generate` `{alias, alg, requireBiometric?: boolean, validitySeconds?: number}` → `{alias, publicKeySpki?}`
  - `keystore.sign` `{alias, base64}` → `{signature}`
  - `keystore.encrypt` `{alias, base64}` → `{iv, ciphertext}`
  - `keystore.decrypt` `{alias, iv, ciphertext}` → `{base64}`
  - `keystore.list` `{}` → `string[]`
  - `keystore.delete` `{alias}`
- `speech.tts` (low): Read text aloud with the phone's voice.
  - `speech.speak` `{text, lang?, rate?: number, pitch?: number, id?}` → `{id}`
  - `speech.stop` `{}`
  - `speech.voices` `{}` → `{name, lang, offline}[]`
  - event `speech.done` `{id}`
  - event `speech.error` `{id, code}`
- `speech.recognize` (medium): Speech to text after a tap, while the app is open.
  - `speech.recognize` `{lang?, offline?: boolean}` → `{text, alternatives: string[]}`
  - `speech.cancel` `{}`
  - event `speech.partial` `{text}`
- `clipboard.read` (medium): Paste from the clipboard after a tap.
  - `clipboard.readText` `{}` → `{text}`
- `clipboard.watch` (special): Watch the clipboard while open (special, asks later).
  - `clipboard.watchStart` `{}`
  - `clipboard.watchStop` `{}`
  - event `clipboard.changed` `{text: string|null}`
- `device.id` (medium): A device id for the app that other apps cannot see; the same app gets the same id.
  - `device.id` `{}` → `string`
- `media.drm` (medium): DRM-protected media. No bridge method.
- `midi` (medium): Web MIDI with sysex. No bridge method.
- `payments.request` (medium): Web Payment Request to installed payment apps. No bridge method.
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

- clipboard (`clipboard.read`): `readText` works only within 5 s of a tap. `navigator.clipboard.readText` uses it automatically.
- clipboard watch (`clipboard.watch`, SPECIAL: the user grants it from the app's card on the dashboard; foreground only): `watchStart` starts reporting copies, `watchStop` stops. Each new copy arrives as `clipboard.changed`: `text` is the plain text, at most 64 KiB, or null when the copy is not text (images, files) or is marked sensitive (a password or one-time code copied by a password manager). The listener ends when the app leaves the screen. Android only tells an app about clipboard changes while the app is in front, so copies made in other apps are not seen, except in keyboard mode: when the app also holds `ime` and Deft's keyboard is the phone's chosen keyboard, its keyboard page may call `watchStart` too, and then gets every copy made in any app while that page is open and listening (never queued; it ends with `watchStop`, when the keyboard page closes or another keyboard is chosen). Clipboard text is sent to the app only; the launcher never logs it.
- display (`display`): `setOrientation` `orientation` is `any`, `natural`, `portrait`, `landscape`, `portrait-primary`, …; `secure` (no screenshots, blank in Recents and screen sharing; cleared when the app closes), `hideOverlays` (Android 12+; other windows cannot draw over the app). `navigator.wakeLock.request('screen')`, `screen.orientation.lock()` and `window.print()` use them automatically.
- torch (`torch`): `set` turns the back camera flashlight on or off (`level` `1` to `maxLevel`, default the strongest); `state` `on` follows the flashlight even when the user or another app switched it). Foreground only: the light goes off when the app leaves the screen. Devices without a flash fail `set` with `unsupported`.
- pip (`pip`): `enter` shows the app in a small picture-in-picture window now; `setAuto` does the same when the user leaves the app (Home). `aspect` is `w:h` such as `16:9` (the default). Foreground only. Window changes arrive as `pip.changed`. Devices without picture-in-picture fail with `unsupported`.
- sensors (`sensors`): `list` (`maxRange` and `resolution` in the sensor's unit; proximity with maxRange 5 and resolution 5 is near/far only) for `stepCounter`, `stepDetector`, `light`, `pressure`, `proximity`, `magnetometer`, `humidity`, `ambientTemperature`, `accelerometer`, `gravity`, `linearAcceleration`, `rotationVector` (only the ones the device has); `subscribe` `rateHz` 1 to 50 (default 5), at most 4 at a time; readings arrive as `sensors.reading`. Types: proximity = near/far only (0 or maxRange), never a distance; accelerometer = m/s² including gravity (about 9.8 at rest), present on every phone; gravity, linearAcceleration and rotationVector need a gyroscope and are missing on many budget phones, so check `list` and fall back to accelerometer minus the reading taken while still (holds only if the phone does not tilt); linearAcceleration = m/s² without gravity, x/y/z in the phone's frame (distance moved = integrate twice, reset velocity to 0 whenever the phone is still; only rough, often 10-30% off over a metre, drift grows with time); gravity = m/s², the tilt direction; rotationVector = orientation quaternion, use it for heading and tilt instead of raw magnetometer; magnetometer = µT, disturbed by metal and magnets; light = lux; pressure = hPa, about 8 m of altitude per hPa, relative changes only; humidity and ambientTemperature are missing on most phones; stepCounter = cumulative steps since boot, stepDetector = one event per step. Foreground only: an app's sensors stop when it leaves the screen. `stepsToday` `days` are 30 local days, oldest first, last is today: daily totals the launcher keeps itself, also while the app is closed and in background runs. Counting starts at the first `stepsToday` call, so earlier days are 0 because they are unknown, not because nothing was walked. Tell the user this (e.g. "Step history starts today; earlier days show 0"), and do not present a short history as a full one. `stepsToday`, `stepCounter` and `stepDetector` need physical activity access, else `os_permission_missing`; the first `stepsToday` must come from the app on screen to ask for it.
- system stats (`system.stats`): Bytes for memory and storage; `status` is `none`, `light`, `moderate`, `severe`, `critical`, `emergency` or `shutdown`; `headroom` about 0 to 1 (1 = throttling, null if unknown); `level` percent; `currentMa` sign depends on the device, null if unsupported; `cpuFreq` MHz per core, left out when unreadable. What it does not have: no phone-wide CPU load percentage and no SoC or skin temperature. The only temperature is `battery.tempC`, and `thermal.status` is a band, not degrees. When the user asks for CPU load or skin temperature, say the phone does not expose it to apps, then show what is there (`cpuFreq`, `battery.tempC`, `thermal.status`). Never estimate or invent a number. For a live gauge, see `skill.read name=deft-design/references/recipes/widgets.md`. At most one call a second per app (`rate_limited`). Works in background runs.
- audio (`audio.control`): `setVolume` (`stream` one of the `getVolumes` names; `value` a whole number, clamped to 0..max; shows the system volume panel; a change that would turn on silent needs Do Not Disturb access, else `os_permission_missing`); `setRingerMode` `mode` (`normal`, `vibrate`, `silent`; `silent` needs Do Not Disturb access, else `os_permission_missing`); `devices` lists output devices (`type` `speaker`, `earpiece`, `wired`, `bluetooth`, `usb`, `other`); `route` `target` (`speaker`, `earpiece`, `bluetooth`, `default`) picks where call-style audio plays (Bluetooth includes LE Audio headsets); the phone goes back to its default output when the app leaves the screen or loses `audio.control`. Foreground only.
- dnd (`dnd`): `filter` is `all`, `priority`, `alarms` or `none`; `requestAccess` opens the system Do Not Disturb access screen once (the call waits until the user is back in the app and reads the state then; it returns at once if the screen did not cover the app). Without access `set` gives `os_permission_missing`. Foreground only.
- keystore (`keystore`): keys made here stay on this phone; the app gets public keys, signatures and ciphertext, never key material. `generate` (`alias` 1 to 64 letters, digits, `_` or `-`; `alg` `EC_P256` or `AES_256`; `requireBiometric` `"true"` locks the key with fingerprint or face, and `validitySeconds` 0 to 3600 (default 0, every use asks) keeps it unlocked that long; needs `requireBiometric`) `publicKeySpki` is base64 SPKI (EC keys only); `sign` is SHA-256 ECDSA (EC) with a base64 DER `signature`; `encrypt` is AES-GCM; `delete` is confirmed every time and cannot be undone. Keys belong to the app and no other app sees them. Foreground only. A locked key shows a fingerprint or face prompt; a failed or cancelled check gives `cancelled`.
- speech (`speech.tts`, `speech.recognize`): `speak` (`rate` and `pitch` 0.25 to 4, default 1; text up to 4000 characters) ends with `speech.done` or `speech.error` (`code` `interrupted` when another app stopped the phone's voice); the voice is shared by every app: a new `speak` replaces the app's own speech but waits behind another app's; `stop` stops the voice only while the app's own speech is playing. `recognize` (`offline` true prefers on-device recognition) listens for one utterance (`alternatives`: up to 5 other guesses, best first, without `text`); partial text arrives as `speech.partial`. `cancel` ends listening. No result within 60 s gives `cancelled`. Listening needs the microphone grant, the app on screen and a tap in it within 5 s; it stops when the app leaves the screen.
- Standard web APIs behind a grant, no bridge call: `haptics` (`navigator.vibrate`), `media.drm` (Encrypted Media Extensions / Widevine), `midi` (Web MIDI with sysex), `payments.request` (`PaymentRequest`, paid through installed payment apps), `network.open` (`fetch`, XHR, `WebSocket`, `EventSource`, images and media from any `https:` / `wss:` origin; reading a response still needs the server's CORS headers), `network.user` (servers the user adds on the app's card in Settings count like allowed `network` origins), `wasm` (`WebAssembly` compiles and runs the `.wasm` files in the app, or hash-pinned `.wasm` dependencies; declare it, then load the file with `fetch` and `WebAssembly.instantiate`. A `.wasm` from another site must be a manifest `dependencies` entry with its SRI hash (never `null`: WebAssembly is not pinned on first download); the launcher downloads and checks it, then the page fetches the served copy at `/_deft/deps/<host>/<path>`, e.g. `fetch("/_deft/deps/cdn.example.com/lib@1.0.0/x.wasm")`, never the remote URL), `storage.large` (no call: the app package may be larger than the usual limit, up to the free space on the phone and 2 GiB, with binary files up to 200 MiB; the user grants it, and only a granted app gets the larger cap). Asset packs, with or without `storage.large`: manifest `"assetPacks": [{"name": "europe", "url": "https://cdn.example.com/maps@1.0.0/europe.zip", "sha256": "<64 lowercase hex of the zip>", "size": <zip bytes>}]` (at most 8; name `[a-z0-9-]`, 1 to 32 chars; https `.zip` URL, no query). The consent screen shows the size; the launcher downloads, checks size and hash, unpacks it and serves it at `/_deft/packs/<name>/<path>` (read with `fetch` or use in `<img>`/`<audio>`). Packs hold data and media only (no HTML, JS, CSS or SVG; lowercase paths). The app's files plus all packs must fit in its package cap, so big packs need `storage.large` (lint FL723)., `net.sockets` (no call of its own: the `net.*` methods may connect to addresses outside the LAN, so the app declares it and the user grants it along with `network.open`; a LAN-only app needs neither), `web.embed` (scripts, iframes, `fetch` and images from the origins listed in manifest `embeds`, e.g. `["https://js.stripe.com", "https://*.js.stripe.com"]`: at most 16, `https://` only, `*.` only as the leftmost label, no IPs or localhost; the user approves each origin and can refuse some; that code runs with all of the app's grants; load SDKs the way their docs say, e.g. a `<script>` element created from `main.js`, since Trusted Types lets script URLs through only for approved origins). Images and media load from the same origins as `fetch`. `<input type="file">` (with `capture`) and the Fullscreen API need no grant.
- device admin (`device.admin`, SPECIAL, one app at a time: the user grants it from the app's card on the dashboard, and the same sheet asks Android to activate Deft as a device admin app; until that is on, `lockNow` returns `os_permission_missing` with message `Device admin app`): `admin.lockNow` locks the screen at once, like the power button. It works from the app on screen and from background runs (lock on a trigger); at most one lock every 30 seconds, sooner gives `in_use`. `admin.status` `active` says whether Android has the launcher's device admin on. The device admin can only lock the screen: there is no wipe, no password or screen-lock rules, no camera switch, and no method will add them (wipe is refused by design). While it is on, Android will not uninstall Deft. Revoking the grant or removing the app turns the device admin off; the user can also turn it off in Android Settings under Security, Device admin apps.
- device (`device.id`, works in the background too): `id` is a 32-character hex string, the same every time this app opens on this phone and different for every other web origin. Other apps and origins cannot see it. Clearing app data on the phone or reinstalling the launcher gives a new id.
