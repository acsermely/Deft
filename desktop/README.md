# Barebone for the desktop (prototype)

A small Rust program that opens each installed website in its own system webview and gives it the same
`window.barebone` bridge as on Android. Every web app is a Mac app of its own, with its own process, Dock icon and macOS
permissions; Barebone itself is the menu bar item that installs, updates and removes them. It runs on macOS 14 or newer.
Linux is not done: `src/host`, `src/ui.rs` and the native modules still use macOS APIs.

```bash
cargo run                                   # start the service (menu bar item); without Barebone.app it opens apps itself
cargo run -- install https://files.app.acsermely.hu
cargo run -- open Files
cargo test
scripts/bundle-mac.sh                       # dist/Barebone.app, signed for this Mac only
cargo run --example offline -- https://site # do service workers run in the system webview?
```

Data is in `~/Library/Application Support/Barebone` (`BAREBONE_DATA_DIR` changes it): installed apps, grants, audit log.

| File | What it does |
|---|---|
| `src/host.rs`, `src/host/` | event loop of the service and of each web app: window, webview, link policy, single-instance socket |
| `src/bridge.rs` | the page protocol: origin, capability, arguments, grant, then the module |
| `src/catalog.rs` | the merged catalog, narrowed to the methods marked for this platform |
| `src/registry.rs`, `src/store.rs` | installing websites; grants, picked folder, audit log |
| `src/local.rs` | the apps the Agent makes: their files, address (`barebone-app://<slug>/`), page policy and manifest rules |
| `src/events.rs` | events from macOS callbacks to the page of the right app |
| `src/launchers.rs` | the Mac app of each web app in `~/Applications/Barebone`; it holds a copy of this program |
| `src/ui.rs` | dialogs, the menu bar item and the menus with the standard shortcuts |
| `src/modules/` | the native side of the bridge, one file per area |
| `assets/theme.css` | a copy of what `scripts/web-runtime.ts` generates; `scripts/check.ts` compares them |

A method exists here when its entry in `android/bridge/<module>/catalog.json` has `"macos": true`.

Installing an app allows what its install sheet lists. For files the question is the folder picker: an app reaches only
the folder chosen there. An app allowed `files.all` reaches the whole home folder instead, except `Library`,
`Applications` and the hidden files and folders directly in home. Anything not allowed yet is asked in one question when the app opens, and
macOS asks its own (calendar, notifications) right after, for each web app.

The web Agent's apps live in `local/<slug>` in the data folder. It stages changes in `staging/`, and applying them reloads
the app's open window. Uninstalling such an app moves its folder to the Trash.

Differences from Android:

- `ble.*` device ids are UUIDs macOS makes up for this Mac, not addresses. An advertisement carries only service UUIDs and a name.
- `usb.requestPermission` does not ask: macOS has no such question.
- `wifi.suggest` joins the network now, after a confirmation.
- The Agent cannot import apps from a folder (`develop.importAccess` says it is not available).
- Agent-made apps have no service worker, and a plain icon.

Not here: push messages and passkeys (both need a build signed with an Apple developer account), phone hardware and roles
(SMS, calls, NFC, sensors), geofences, receiving shares, background runs of a closed app, and a screen to change a
grant after the first answer.
