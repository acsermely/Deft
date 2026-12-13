<!-- GENERATED from android/app/bridge/js-bridge/system.md. Do not edit. -->
# JS bridge: installed apps, usage, accounts, sign-in, passkeys, push

<!-- generated:methods -->
Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.

- `apps.list` (special): See installed apps and their icons (special, asks later).
  - `apps.list` `{}` → `{package, label, system}[]`
  - `apps.icon` `{package}` → `string`
- `apps.launch` (medium): Open another app installed on this phone, while the app is open.
  - `apps.launch` `{package}`
- `usage.read` (special, full build only): See app usage times (special, one app at a time, asks later).
  - `usage.stats` `{sinceMs: number, untilMs: number}` → `{package, foregroundMs, lastUsed}[]`
- `accounts.own` (medium): The app's own accounts in system Settings, with a sync that wakes it (background trigger sync).
  - `accounts.add` `{name}` → `{name, shownAs}`
  - `accounts.list` `{}` → `{name, periodicSeconds}[]`
  - `accounts.remove` `{name}`
  - `accounts.requestSync` `{name}`
  - `accounts.setPeriodicSync` `{name, seconds: number}`
- `accounts.read` (special): See the other accounts on the phone that Android shows the launcher (special, asks later; foreground only).
  - `accounts.listAll` `{}` → `{name, type}[]`
- `auth.session` (medium): Sign in with a website in the browser (Custom Tab) and get the redirect back, while the app is open.
  - `auth.prepare` `{}` → `{nonce, redirectUri}`
  - `auth.start` `{url, nonce}` → `{url}`
- `webauthn` (medium): Passkeys for the app's own website through Android's passkey sheet, after that website allows the app, while the app is open (Android 14+).
  - `passkeys.status` `{}` → `{supported, origin}`
  - `passkeys.create` `{requestJson}` → `{responseJson}`
  - `passkeys.get` `{requestJson}` → `{responseJson}`
- `push` (medium): Push messages from the app's server through a UnifiedPush distributor such as ntfy (no Google services); a closed app gets them as a background run, a notification or on next open.
  - `push.register` `{}` → `{endpoint}`
  - `push.unregister` `{}`
  - `push.status` `{}` → `{registered, endpoint?, distributor?}`
  - event `push.message` `{base64}`
  - event `push.endpointChanged` `{endpoint}`
  - event `push.unregistered` `{}`
<!-- /generated -->

## Arguments and behaviour

Use `call(method, args)` from `/_deft/v1/bridge.js`. Basics, errors and events: `skill.read name=js-bridge/basics`.

- apps (`apps.list`, SPECIAL: the user grants it from the app's card on the dashboard, after the screen lock; foreground only): `list` → `[{package, label, system}]`, launchable apps only, one row per package, sorted by name, without the launcher itself; `icon` `{package}` → base64 PNG (96 px) of that app's icon.
- apps (`apps.launch`, foreground only): `launch` `{package}` opens that app. The launcher itself is refused (`unsupported`).
- usage (`usage.read`, SPECIAL, one app at a time; foreground only): `stats` `{sinceMs, untilMs}` (epoch milliseconds, `sinceMs` before `untilMs`, at most 366 days) → `[{package, foregroundMs, lastUsed}]`, most used first, apps with no foreground time left out. The user turns on Usage access in system settings; until then the call returns `os_permission_missing` with message `Usage access`.
- sign-in (`auth.session`, needs its grant; foreground only): `auth.prepare` → `{nonce, redirectUri}`. Put `redirectUri` in the sign-in URL as `redirect_uri`, and always use PKCE and a `state` value: any Android app can register the same custom scheme and may receive the redirect instead, so the code alone must be useless without your PKCE verifier. Then call `auth.start {url, nonce}` from a tap handler (url must be `https://`); it opens the page in a Custom Tab and resolves with `{url}`: the full redirect URL, which carries the code, and brings the app back to the front. Without a tap in the app within the last 5 s it rejects with `not_granted` ("needs a tap"). It rejects with `cancelled` when the user closes the tab or after 10 minutes. A nonce works once, for the app that made it, and expires after 10 minutes.
- passkeys (`webauthn`, needs its grant; foreground only, not in the agent's Preview; Android 14+): for the app's **own** website only. Plain WebAuthn does not work in Deft apps; with the `webauthn` grant the injected client maps `navigator.credentials.create/get({publicKey})` onto these calls (options as JSON with base64url buffers; the answer is a `PublicKeyCredential`-like object whose `toJSON()` is `responseJson`; `PublicKeyCredential.parseCreationOptionsFromJSON` / `parseRequestOptionsFromJSON` are added if missing; no conditional mediation), so the same rules below apply. Without the grant `navigator.credentials` keeps WebView's own (refusing) behaviour. The manifest names the websites: `"passkeys": {"rpIds": ["example.com"]}` (at most 4 lowercase domains; no IP, `localhost`, `.internal`, `.local`, `.localhost`, `.test`). The website must opt in twice: `https://<rpId>/.well-known/assetlinks.json` with `delegate_permission/common.get_login_creds` for the launcher's package and certificate, and `https://<rpId>/.well-known/deft.json` = `{"passkeys": {"origins": ["<origin id>"]}}`, where the origin id is the first label of the app's origin (`location.hostname.split('.')[0]`). `passkeys.status` → `{supported, origin}`: `origin` (`android:apk-key-hash:…`) is what the server must accept as `clientDataJSON.origin`, not the page origin. `passkeys.create {requestJson}` and `passkeys.get {requestJson}` take the WebAuthn options as a JSON string (`PublicKeyCredentialCreationOptionsJSON` with `rp.id`, or `PublicKeyCredentialRequestOptionsJSON` with `rpId`; base64url fields; at most 16 KB; no `mediation`) and resolve with `{responseJson}` (the `PublicKeyCredential` as JSON) for the server to verify. Errors: `not_granted` when the rpId is not in the manifest or the website has not listed the app; `cancelled` when the user closes the sheet; `unsupported` with no provider, no passkey (get) or Android below 14; `in_use` while another request of the app is open; `invalid_args` for bad JSON.
- push (`push`, medium; no Google services, needs a UnifiedPush distributor app such as ntfy on the phone): `register` → `{endpoint}`, the URL your server POSTs messages to (body at most 4096 bytes; bigger ones are dropped). Fails with `unsupported` "Install a UnifiedPush distributor such as ntfy" when none is installed, or when the distributor does not answer within 15 s. Calling it again returns the same endpoint. `unregister` drops the endpoint; `status` → `{registered, endpoint?, distributor?}` (`distributor` is the push app's package name). Event `push.message` `{base64}` (the raw message bytes) reaches the open page at once. When the app is closed the event waits for the next open, and also: with the `background` grant and the manifest trigger `push`, the background module runs with `payload` `{base64}`; otherwise, when the message is JSON with string `title` and `body`, it shows as a notification on the app's default channel (tap opens the app). Event `push.endpointChanged` `{endpoint}` when the distributor gives a new endpoint (send it to your server); `push.unregistered` `{}` when the distributor dropped the app (register again). Revoking `push` or removing the app unregisters it. Messages and endpoints are never written to the audit log.
- accounts (`accounts.own`, medium; works in background runs too): the app's own accounts in the phone's account list (system Settings → Accounts, under "Deft apps"), shown as "<name> · <App name>". No passwords or tokens are stored: keep sign-in data in the app's own storage. `add` `{name}` (trimmed, 1 to 64 characters, no control characters; at most 8 per app; adding an existing name is fine) → `{name, shownAs}`; `in_use` when another app with the same app name already has that name. `list` → `[{name, periodicSeconds}]`, this app's accounts only (`periodicSeconds` 0 when none is set). `remove` `{name}`. `requestSync` `{name}` asks Android to sync that account soon; `setPeriodicSync` `{name, seconds}` (0 turns it off, else 900 to 2592000) asks for a sync about that often (Android may delay it, and skips it while the user has turned off auto-sync). A sync wakes the app's background module with trigger `sync` `{account: name}`: declare `"sync"` in `background.triggers` and hold `background`, otherwise the sync does nothing. Unknown names fail with `invalid_args` "no such account". The user can remove an account in Settings; uninstalling the app or revoking `accounts.own` removes all of them. "Add account" in Settings only says to add accounts from the app.
- accounts (`accounts.read`, SPECIAL: the user grants it from the app's card on the dashboard; foreground only): `listAll` → `[{name, type}]`, e.g. `{name: "me@example.com", type: "com.google"}`. On Android 8 and newer this is only the accounts Android lets the launcher see: those whose app made them visible to other apps, and contact-syncing accounts while the launcher has the contacts permission; many accounts are left out, and the list may be empty. Accounts added by Deft apps (`accounts.own`) are never listed.
