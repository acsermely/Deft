# Barebone for the desktop (prototype)

A small Rust program that opens each installed website in its own system webview and gives it the same
`window.barebone` bridge as on Android. It runs on macOS 14 or newer and on Linux with WebKitGTK 4.1.

On macOS every web app is a Mac app of its own, with its own process, Dock icon and macOS permissions; Barebone itself is
the menu bar item that installs, updates and removes them. On Linux every web app is a process of its own with an entry in
the desktop's app list. Barebone is a small window with the installed apps, and a tray item where the desktop has a tray.
Where there is none (stock GNOME), closing the window ends Barebone; the web apps go on, and start it when they need it.

```bash
cargo run                                   # start the service (menu bar item); without Barebone.app it opens apps itself
cargo run -- install https://files.app.acsermely.hu
cargo run -- open Files
cargo run -- list                           # also: uninstall <name>
cargo run -- export Notes                   # Notes.barebone, an app the Agent made, as a file to send
cargo run -- Notes.barebone                 # install an app file after asking (or: install <file>)
cargo test
scripts/bundle-mac.sh --dev-key             # dist/Barebone.app for this Mac, with a throwaway key
scripts/install-linux.sh                    # ~/.local/bin/barebone and its entry in the app list
scripts/package-linux.sh                    # dist/barebone_*.deb, and an Arch package where makepkg is installed
cargo run --example offline -- https://site # do service workers run in the system webview?
```

Building on Linux needs GTK 3, WebKitGTK 4.1, libxdo, CMake and a C compiler (Arch: `webkit2gtk-4.1 xdotool cmake`). The
packages run on Ubuntu 24.04 or newer and on Arch-based systems; `packaging/aur/PKGBUILD` builds from source for the AUR.
`scripts/repo-linux.sh` makes the signed apt and pacman repositories from them; `web/README.md` has the release steps.

Linux has no single system behind every method, so parts of the bridge need a service that may not be there. Without it
the method answers `unavailable` and names it.

| Methods | What they use |
|---|---|
| the tray item | libayatana-appindicator |
| `keystore.*` | a running keyring: GNOME Keyring, KeePassXC or KWallet |
| `ble.*` | BlueZ |
| `wifi.*` | NetworkManager, or iwd where that runs alone |
| `alarms.*` | systemd's user timers: one timer for the next alarm, so it rings with Barebone closed |
| `calendar.*`, `contacts.*` | Evolution Data Server, which GNOME's Calendar and Contacts use and which holds the online accounts |
| `audio.*` | `pactl`, with PipeWire or PulseAudio |
| media controls | MPRIS: each app that plays is a player of its own |
| `media.query` | the Pictures and Videos folders |
| `speech.speak` | speech-dispatcher and a voice such as espeak-ng (the packages install both) |
| `location.*` | GeoClue and a location agent (GNOME and KDE run one; other desktops need one started) |
| `net.discover` | Avahi |

An app the Agent made can be saved as a `.barebone` file: `barebone export <id|name> [file]`, or Export in the menu
of the menu bar or tray item (on Linux also in the Barebone window). It is a ZIP archive of the app's files, with the manifest first. No saved data and no permissions are in
it, and it is not signed, so open one only if you trust who sent it. Opening it installs the app after asking. If an app
with that name is already installed, you choose between replacing it and installing a copy. A replaced app keeps its
address, saved data and permissions; a capability the new version adds is asked for when the app opens. Websites have no
such file: install them from their address. A website's manifest is read again when its app opens (at most every ten
minutes): a permission it adds is asked for at its first use or the next time the app opens, and one it removes loses
its grant.

Data is in `~/Library/Application Support/Barebone`, on Linux in `~/.local/share/barebone` (`BAREBONE_DATA_DIR` changes
it): installed apps, grants, audit log, the errors of the apps the Agent makes (`logs/`), and on Linux the page data of each app.

| File | What it does |
|---|---|
| `src/host.rs`, `src/host/` | event loop of the service and of each web app: window, webview, link policy, single-instance socket |
| `src/cli.rs` | the `barebone` command |
| `src/bridge.rs` | the page protocol: origin, capability, arguments, grant, then the module |
| `src/catalog.rs` | the merged catalog, narrowed to the methods marked for this platform |
| `src/registry.rs`, `src/store.rs` | installing websites; grants, picked folder, audit log |
| `src/local.rs` | the apps the Agent makes: their files, address (`barebone-app://<slug>/`), page policy and manifest rules |
| `src/bundle.rs` | the `.barebone` app files: export, and import checks (all or nothing, in `tmp/` until the answer) |
| `src/logs.rs` | the errors of the apps the Agent makes, in a private file per app, for `develop.logs` |
| `src/events.rs` | events from system callbacks to the page of the right app |
| `src/launchers.rs`, `src/launchers/` | macOS: the Mac app of each web app in `~/Applications/Barebone`, and the library they load. Linux: its desktop entry, which starts `barebone run <id>` |
| `launcher/` | macOS: the small program inside each of those apps; checks and loads the library |
| `src/update.rs` | macOS: finds, checks and installs a new Barebone.app |
| `src/ui.rs`, `src/ui/` | dialogs, the menu bar or tray item, the Mac menus, and the Barebone window on Linux |
| `src/modules/` | the native side of the bridge, one file per area |
| `assets/theme.css` | a copy of what `scripts/web-runtime.ts` generates; `scripts/check.ts` compares them |

A method exists here when its entry in `android/bridge/<module>/catalog.json` has `"macos": true` or `"linux": true`.

WebKitGTK does not say which frame posted a message, and every frame sees the message handler. So on Linux the script in
the main frame marks its messages with a secret made for that window, and the host drops the rest (`src/host/web/linux.rs`).

Installing an app allows what its install sheet lists. For files the question is the folder picker: an app reaches only
the folder chosen there. An app allowed `files.all` reaches the whole home folder instead, except `Library`,
`Applications` and the hidden files and folders directly in home. Anything not allowed yet is asked in one question when the app opens, and
macOS asks its own (calendar, notifications) right after, for each web app.

The web Agent's apps live in `local/<slug>` in the data folder. It stages changes in `staging/`, and applying them reloads
the app's open window. Uninstalling such an app moves its folder to the Trash.

Differences from Android:

- On macOS `ble.*` device ids are UUIDs made up for this Mac, not addresses. An advertisement carries only service UUIDs and a name.
- `usb.requestPermission` does not ask: macOS has no such question.
- `wifi.suggest` joins the network now, after a confirmation.
- The Agent cannot import apps from a folder (`develop.importAccess` says it is not available).
- Agent-made apps have no service worker, and a plain icon.

On Linux also:

- No speech recognition, `files.share` or `wifi.suggest`: Linux has no speech service or share menu, and joining a
  network and sharing by e-mail are written but not tried on a real system yet.
- `ble.*` device ids are addresses, as on Android. BlueZ does not say who connects to or subscribes at a service here, so
  `ble.serverConnection`, `ble.serverSubscription` and `ble.serverMtu` never come. It also confirms a write before the page
  answers, so the other device does not see that `ble.serverRespond` refused it.
- A repeating event with a rule this program cannot expand shows only its first date.
- NetworkManager gives a signal only in percent, so `rssi` is null there.
- Notifications have no reply field or groups, and a click on one does nothing once its app is closed.
- On Wayland `clipboard.changed` comes only while the app's window has the focus, and the small window of `pip.enter`
  cannot choose its place or stay on top.
- `foreground.start` keeps a closed window's page loaded, but WebKitGTK may slow its timers down.
- Camera, microphone and location through the web APIs ask once per window.

Not here: push messages and passkeys (both need a build signed with an Apple developer account), phone hardware and roles
(SMS, calls, NFC, sensors), geofences, receiving shares, background runs of a closed app, and a screen to change a
grant after the first answer.

## Updates and permissions on macOS

Barebone.app looks for a new version when it starts and every four hours the Mac is awake. The menu then offers "Update to
… and Restart"; nothing is installed before that click. `barebone update` does the same from a terminal. It reads
`Barebone-mac.json` on barebone.dev, whose signature covers the version and the checksum of the download, puts the new
Barebone.app in the place of the old one in one step and starts it. Open web apps go on, and use the new version the next
time they open. A `--dev-key` build has no updates, except from the address in `BAREBONE_UPDATE_SITE`.

macOS ties the permissions a user gave an app to that app's exact signature. So each web app's Mac app holds only a small
launcher that stays the same, and the code is in a library in `lib/` in the data folder, which Barebone.app replaces when
it starts in a new version. macOS asks again only when an app's own bundle changes: its name, its icon, the permission
texts in `scripts/bundle-mac.sh`, or the launcher itself.

The launcher loads only a library signed with Barebone's key, and the hardened runtime keeps other programs from putting
code into it. It also ignores the environment it is started with, `BAREBONE_DATA_DIR` included; only a `--dev-key` build
follows that. This does not stop

- a program that swaps the library in the moment between the check and the load,
- a program that puts back an older library, which we signed too, to use a hole fixed since,
- a program that edits the data folder (grants, the Agent's apps).

A release needs the signing key, `~/.deft-keys/mac-signing.pem`. Make it once with `bun scripts/mac-signing.ts new-key` (from the repo root) and keep a
copy somewhere safe: another key means new launchers, and macOS asking for every permission again. The
same happens on a Mac that switches between a `--dev-key` build and a release.
