# Barebone for the desktop (prototype)

A small Rust program that opens each installed website in its own system webview and gives it the same
`window.barebone` bridge as on Android. Every web app is a Mac app of its own, with its own process, Dock icon and macOS
permissions; Barebone itself is the menu bar item that installs, updates and removes them. It runs on macOS 14 or newer. Linux is not done: `src/host`, `src/ui.rs` and the
native modules still use macOS APIs.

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
| `src/launchers.rs` | the Mac app of each web app in `~/Applications/Barebone`; it holds a copy of this program |
| `src/ui.rs` | dialogs, the menu bar item and the menus with the standard shortcuts |
| `src/modules/` | files, clipboard, notifications, calendar, sign-in, keys (in the Keychain), installed websites (for the Store) |

A method exists here when its entry in `android/bridge/<module>/catalog.json` has `"macos": true`.

Installing an app allows what its install sheet lists. For files the question is the folder picker: an app reaches only
the folder chosen there. An app allowed `files.all` reaches the whole home folder instead, except `Library`,
`Applications` and the hidden files and folders directly in home. Anything not allowed yet is asked in one question when the app opens, and
macOS asks its own (calendar, notifications) right after, for each web app.

Not here yet: opening or sharing files with other apps (a page could write a file and run it), a screen to change a grant after the first answer, and agent-made apps.
