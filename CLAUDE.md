# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Barebone is a stock-Android HOME launcher (one APK, no root, no custom ROM) that runs web apps as first-class apps: any https website (installed from its address, with an optional `barebone` member in its web app manifest) and apps the hosted Agent (`samples/agent`, itself such a website) writes. The launcher holds the OS permissions and roles. Web apps get them only through `window.barebone` / `/_barebone/v1/bridge.js`, per capability, after the user consents. Camera, mic and geolocation stay standard WebView APIs. The goal is native parity: a web app should be able to do anything a sideloaded Android app can, once declared and granted.

One build, applicationId `app.barebone` (debug `app.barebone.debug`), Kotlin namespace `app.barebone`. The bridge is composed of modules: each `android/bridge/<name>/` is a Gradle module with its code, permissions and `catalog.json`, and `android/app/bridge/modules.txt` lists the ones the app contains (`core` is always in). Gradle and `scripts/build-bridge-docs.ts` both read that list. App code reaches some modules (SMS, calls, accessibility, keyboard, ...) through `app.barebone.flavor.FlavorFeatures`. `registry/InstallGate` refuses to install or save an app that declares a capability that is not in the merged catalog.

Docs are for people: `README.md`, `docs/GETTING_STARTED.md`, `docs/how-it-works.md`, `docs/writing-apps.md`. Keep them plain and true to the code, with no plan ids, step numbers or status lines; update them in the same change that changes the behaviour they describe. There is no plan document. Record why a piece of code is the way it is in a comment next to it. Code that only a real phone can prove gets a `DEVICE-UNCHECKED (<area>): ...` note saying what to check (`grep -rn DEVICE-UNCHECKED android/`).

## Commands

Tooling is **Bun** for every repo script and JS tool. Gradle needs **JDK 17 or 21** (newer JDKs can break Gradle 8.9) and `android/local.properties` with `sdk.dir=` (git-ignored).

```bash
bun scripts/check.ts            # the local gate: Kotlin unit tests (app and bridge modules), app unit tests, barebone-lint tests, runtime tests, barebone-design and bridge-doc generated-file checks, sample manifests, lint bundle
bun scripts/check.ts --device   # also instrumented tests on the connected phone (can wipe app.barebone.debug data)
bun scripts/web-runtime.ts <site-folder>   # copy /_barebone/v1 (with a static theme.css) into a folder to host it as a website
```

Android (run from `android/`):

```bash
./gradlew :app:assembleDebug
./gradlew installDebug                                   # debug package app.barebone.debug
./gradlew :app:testDebugUnitTest --tests 'app.barebone.bridge.KeystoreAliasesTest'
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=app.barebone.webview.HostileTest
```

JS tools (each has its own `bun test`; pass a file path or `-t <name>` to run one test):

```bash
cd tools/barebone-lint && bun test                 # lint rules (test/rules.test.js)
cd tools/barebone-runtime && bun test              # /_barebone/v1 runtime tests
cd tools/barebone-design && bun test
bun tools/barebone-lint/cli.js samples/calendar [--profile app|theme] [] [--json]   # lint one app like the device does
```

Regenerators (`check.ts` runs each with `--check` and fails if output is stale):

```bash
bun tools/barebone-design/build.js        # design/tokens/*.json -> tokens.css, Tokens.kt, docs/design/tokens.md, skill tokens.md + APK skill copy
bun scripts/build-agent-skills.ts     # agent/skills/** -> samples/agent/skills/ (+ index.json): the web Agent's bundled docs
bun scripts/build-bridge-docs.ts      # modules.txt + android/bridge/*/ -> merged catalog, agent/skills/js-bridge*.md, BridgeShapes.kt, gen/*Catalog.kt
bun scripts/build-app-skill.ts        # skill/barebone-app/ + docs + agent/skills + runtime -> web/static/skill/ (not committed; the web build runs it, no --check)
cd tools/barebone-lint && bun run build   # -> android/app/src/main/assets/lint/barebone-lint.js (bundles components.css)
```

Web:

```bash
cd web && bun run dev / bun run deploy                     # SvelteKit landing page on Cloudflare Pages (project deft)
./scripts/publish-apk.sh                                    # uploads the APK (served by barebone.dev) to R2 bucket deft-apk
./scripts/publish-desktop.sh                                # builds and uploads the Mac app or the Linux packages, with their signed apt and pacman repositories (web/README.md)
bun scripts/build-samples-site.ts && bun scripts/wrangler.ts deploy  # samples + runtime -> Worker deft-samples (*.app.acsermely.hu)
```

Node and `npx` are not required. Deploy only through `bun scripts/wrangler.ts …`: it refuses unless wrangler is logged in to the `account_id` in the root `wrangler.toml`. Run other wrangler commands as `bunx --bun wrangler …`, or `bun --bun web/node_modules/wrangler/bin/wrangler.js …` from the repo root for the samples Worker. The Worker makes browsers revalidate every asset (`no-cache` with ETags, `workers/samples.js`), so a deploy shows at the next load.

Desktop prototype (`desktop/`, Rust; see `desktop/README.md`; not part of `scripts/check.ts`):

```bash
cd desktop && cargo test && cargo run      # the macOS and Linux service; methods need "macos"/"linux": true in their catalog.json
```

## Sources of truth (do not edit the copies)

| Edit | Generated or copied into |
|---|---|
| `samples/<app>/` | `build/samples-site/` via `scripts/build-samples-site.ts` (with the runtime), deployed to the samples Worker |
| `samples/barebone-bridge.js` | `assets/bridge/barebone-bridge.js` (git-ignored) |
| `skill/barebone-design/` (also symlinked as `.claude/skills/barebone-design`) | `assets/agent/skills/barebone-design/` via `tools/barebone-design/build.js` |
| `design/tokens/*.json` | `barebone-runtime/v1/tokens.css`, `ui/theme/Tokens.kt`, token docs |
| `android/bridge/<module>/catalog.json` and `js-bridge/*.md` (prose), `android/app/bridge/js-bridge/*.md` (doc heads), `android/app/bridge/modules.txt` | `src/main/`: `assets/agent/bridge-catalog.json`, `assets/agent/skills/js-bridge.md` + `js-bridge/`, `java/app/barebone/catalog/BridgeShapes.kt`, and each module's `gen/<Name>Catalog.kt`, via `scripts/build-bridge-docs.ts` |
| `skill/barebone-app/` (hand-written), `docs/writing-apps.md`, `agent/skills/**`, `barebone-runtime/v1`, `tools/barebone-lint/cli.js`, `web/static/llms.txt` | `web/static/skill/barebone-app/` + `.tar.gz` via `scripts/build-app-skill.ts` (the coding-agent skill, generated on every web build, never committed; llms.txt is hand-written) |
| `android/app/src/main/assets/agent/skills/**` | `samples/agent/skills/` + `index.json` via `scripts/build-agent-skills.ts` (the web Agent's docs; skipped by `tools/barebone-lint/cli.js`) |
| `apps/draft/` (the web Agent's sandbox frame), `assets/lint/barebone-lint.js`, `assets/agent/bridge-catalog.json` | `build/samples-site/draft/`, `build/samples-site/agent/` via `scripts/build-samples-site.ts` |
| `barebone-runtime/v1/components.css`, `tools/barebone-lint/src` | `assets/lint/barebone-lint.js` (committed bundle; must match a fresh build) |

## Architecture

```
HomeActivity (native, 2 pages: dot background, widget cards, recents dock, agent bar | all apps; pull-down search; SetupActivity in its own task for home/browser roles)
  -> WebViewHostActivity: one task per app, own WebView profile
       -> installed website: its real origin and CSP; document-start bridge client + theme vars (WebsiteApps, WebManifest)
       -> agent-made app: origin https://<id>.app.barebone.internal, LocalOriginPathHandler serves files + /_barebone/v1/ + CSP
       -> BareboneJsBridge: addWebMessageListener locked to the app origin, main frame only
  -> BridgeService -> bridge modules (contacts, files, calendar, alarms, notify, intents, nfc, bluetooth, usb, ...)
  -> SettingsActivity: own task, bundled page (assets/settings/) at https://settings.barebone.internal; per-app grants, audit log, TOML editor (SettingsBridge, locked to that origin)
  -> AgentLink: the home agent bar opens the installed web Agent (samples/agent), else its page in the Store
```

- **Bridge call path:** `BridgeService.invoke` checks origin, then capability, then the stored grant, then validates arguments against `bridge-catalog.json`. Actions that act for the user need a confirm sheet unless they follow a real tap. Every call goes to the per-app audit log. Events for apps that aren't open are queued until the next open. Background runs happen only for the triggers a manifest declares. BridgeService runs in the foreground so SMS and call events reach it.
- **Apps** declare `capabilities` (each with a user-facing `reason`). A website does it in its W3C manifest's `barebone` member (`registry/WebsiteBarebone`, `registry/WebManifest`) and is asked at the point of use; an agent-made app has a Barebone manifest (`"barebone": 1`, `registry/BareboneManifest`) in `filesDir/barebone/local/<slug>/`. The samples are websites (W3C manifest + `barebone` member), hosted by the `deft-samples` Worker; `scripts/check.ts` validates their `barebone` members against the merged catalog. Apps are shared as plain hosted sites, or an agent-made app as a `.barebone` file: an unsigned ZIP of its folder, without data or grants, that `workspace/AppBundle` and `desktop/src/bundle.rs` read and write by the same rules (change them together). There are no signatures or bundled apps. The Settings page is the launcher's own page, bundled in the APK; it is not an app record, and no web or agent-made app can reach its bridge. It has no network access.
- **Network:** no declarations. Agent-made apps may load from and connect to any `https:`/`wss:` origin (`CspBuilder`); CDN libraries are plain pinned https imports. `net.fetch` needs no capability; `net.local` (LAN) and `net.sockets` (internet sockets) are capabilities.
- **Roles:** the launcher holds HOME and offers the browser and assistant roles. At most one web origin holds `android.role.browser` and one holds `android.role.assistant`. The launcher can also be the default SMS app and dialer; at most one web origin holds `sms` and one holds `calls`.
- **Theming:** `filesDir/config/*.toml` via `ConfigStore` (defaults in `assets/config/`) styles the launcher UI. `config/Palette.kt` injects it into apps as `--bb-*` variables (`theme.css`).
- **Agent:** there is no native agent. The web Agent (`samples/agent`) builds apps through the `develop` bridge module (`apps.develop`), which only reads, searches, stages and applies files; linting, checking, previewing (`apps/draft`) and undo are the Agent's own code, so keep agent logic out of the bridge. Applying goes live at once unless the manifest gains a capability; then the native Apply screen asks, with the lint result from `BareboneLintEngine`.
- Kotlin code is in `android/app/src/main/java/app/barebone/`, one package per area (`bridge/`, `webview/`, `background/`, `location/`, `ui/`, ...). The Settings page's web assets are in `android/app/src/main/assets/settings/`; its Kotlin is `ui/settings/`. Debug-only test hosts are in `src/debug/`.

## Runtime (`/_barebone/v1/`) and design system

- CSS cascade layers are declared in `base.css`: `bb.reset, bb.theme, bb.base, bb.layout, bb.components, bb.utilities`. Apps must link `base.css, tokens.css, components.css, theme.css` in that order (lint FL603). App CSS that isn't in a layer beats every runtime layer.
- Size caps enforced by `tools/barebone-runtime/core.test.js`: `components.css` ≤ 32 KB (it sits close to the cap) and `base.css` ≤ 16 KB.
- Offline mode is handled by each app's own service worker (`sw.js`), never by the launcher. Give every hosted app you build one, from `skill/barebone-design/references/recipes/offline.md`.
- In app code, lint forbids raw `@keyframes`, `cubic-bezier()`, `steps()` and millisecond literals (FL627/628/631); use the motion tokens and `motion.js`. The full rules are in `skill/barebone-design/` (read it before building app UI or CSS).
- Press feedback: the WebView tap highlight is off for the whole page. Runtime controls and `[data-bb-press]` draw a state layer through the registered `--bb-press-layer` property as a `background-image`, so component rules must not set the `background` shorthand at press time.
