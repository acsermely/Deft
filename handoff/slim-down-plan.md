# Deft Barebone plan

## Goal

A minimal Android launcher that installs **any website** as an app and gives it **every native power the OS allows**, each behind a user grant. App development should not be gated by Apple or Google. One APK for now (today's "full"), built from a **composable bridge** so a reduced build (Play, iOS host, Linux runtime) can be assembled later without touching shared code.

## Principles

1. **Nothing is cut from the bridge.** Every capability stays; the grant is the only gate. The slim-down removes launcher chrome and packaging, not powers.
2. **The grant system carries all the weight**: declared reason, consent sheet, per-call confirm for actions taken on the user's behalf, audit log, revoke from the dashboard. It must be the most carefully built part.
3. **Use what the WebView already does**: service workers, Cache API, IndexedDB, per-origin storage, WebView permission requests. Build only what it lacks.
4. **One bridge, no polyfills.** `deftBridge` is the API layer. It is not shaped after web specs.
5. **Composable by construction.** A capability group is a self-contained unit; a build is a list of units.
6. **Platform-neutral contract.** The catalog and JS client describe capabilities, not Android classes, so other hosts can implement the same contract later.

## Target architecture

```
Launcher (native, minimal)            theme TOML -> launcher colors + injected --deft-* vars
  -> install: any https site, W3C manifest.json (+ optional "deft" member)
  -> WebViewHostActivity: one task + one WebView profile per app, real origin
       -> document-start script: deft-bridge.js client + theme vars
       -> WebView permission requests -> grants table
  -> BridgeService -> module registry -> bridge modules (each its own Gradle module)
  -> Dashboard: grants, audit log, background triggers
  -> Agent (dev harness, OpenRouter) -> local-origin apps (lint runs here only)
```

### App manifest

Standard W3C `manifest.json` (`name`, `icons`, `start_url`, `scope`, `theme_color`, `display`). Deft extras sit in one member:

```json
"deft": {
  "capabilities": [{ "id": "contacts.read", "reason": "..." }],
  "triggers": [{ "type": "push" }, { "type": "periodic", "every": "1h" }],
  "handles": { "mimeTypes": ["image/*"] },
  "widget": { "page": "./widget.html", "sizes": ["1x1"] }
}
```

A site with no manifest or no `deft` member still installs: it gets standard web APIs and the theme.

### Link routing

The launcher holds the default-browser role itself, so every http/https link that no verified native app claims reaches Deft. Deft routes it in this order:

1. **Native app.** Verified App Links (for example the official Facebook app) never reach Deft; Android routes them first. For links Deft receives, it queries `ACTION_VIEW` handlers and forwards to a non-browser native app that declares the host (unverified handlers Android 12+ would not route by default).
2. **Deft app.** The link falls inside an installed app's `scope` -> open it in that app's WebView.
3. **Browser.** Forward to the user's fallback browser (Chrome by default, chosen in settings), by setting its package explicitly so the link never loops back to Deft. Setting: full browser or Chrome Custom Tab.

Inside an app's WebView the same order applies to out-of-scope navigations. Deft itself is never a fallback browser. The existing `<queries>` for `VIEW` https cover the handler lookup.

The `role.browser` capability (a web app acting as the browser) stays: when an app holds it, step 3 goes to that app instead of the fallback browser.

### Composable bridge

Each capability group is one Gradle library module, `android/bridge/<group>/`, containing:

- Kotlin module class implementing a `BridgeModule` interface (capabilities, method handlers, events, triggers it can fire)
- its own `AndroidManifest.xml` fragment: permissions, services, receivers, roles. The Android manifest merger means an absent module adds no permission.
- its catalog fragment (`catalog.json`) and docs (`js-bridge/<group>.md`)
- its tests

The app module's dependency list *is* the build composition. `scripts/build-bridge-docs.ts` merges the fragments of the modules in the build into the build's catalog, agent docs and `BridgeShapes.kt`. `InstallGate` refuses capabilities that the build's catalog does not contain: generic, with no flavor logic. A future Play build is a second app module (or flavor) with a shorter dependency list.

Suggested groups: core (grants, audit, events, confirm), contacts, calendar, files, media, notifications, alarms, intents, share, sensors, location, bluetooth, nfc, usb, net, audio, speech, keystore, accounts, display, background, push, widgets, tiles, wallpaper, roles-browser, roles-assistant, sms, telephony, a11y, ime, notification-listener, admin, payments.

### Platform-neutral catalog

- Core names are neutral (`contacts.*`, `ble.*`, `notifications.*`, `files.*`). Android-only surfaces are namespaced: `android.sms.*`, `android.telephony.*`, `android.intents.*`, `android.ime.*`, `android.a11y.*`, `android.admin.*`. Fix today's inconsistent names (`notify.*` vs `notifications.*`, `telephony.*` under `calls.*` capabilities, `fgs.*`).
- Every method carries an availability entry per platform (`android`, `ios`, `linux`, `windows`, `macos`); only `android` is filled for now.
- `deftBridge.supports(id)` and a capabilities map for discovery.
- Typed errors: `NotSupported` (platform cannot), `Denied` (user said no), `Unavailable` (hardware off or missing).
- No Android types in arguments: content URIs, intents and SAF trees become opaque handles; binary is always `ArrayBuffer`.
- Background work is declarative (`deft.triggers`), never "run anytime".
- The JS client (`deft-bridge.js`) knows only the message protocol, never the platform.

## Kept as is (or nearly)

- Theme system: TOML -> `Palette.kt` -> launcher colors and `theme.css` / `--deft-*` vars.
- The whole bridge, all roles (browser, assistant, SMS, dialer, keyboard, accessibility, notification listener, device admin, NFC payment).
- App-facing surfaces: home-screen widgets, Quick Settings tiles, live wallpaper, picture-in-picture.
- Background: headless runner, all triggers (push, alarms, notification actions, periodic, boot, charging), UnifiedPush.
- Grants, audit log, dashboard.
- Agent harness, OpenRouter sign-in, agent tools and sessions.
- Runtime `/_deft/v1/` and design system, for agent-made apps.

## Cut

| What | Where (roughly) |
|---|---|
| play/full flavors, `FlavorFeatures`, `FullOnlyCapabilities`, flavor branches in `InstallGate`, doubled generated files | `build.gradle.kts`, `src/play/`, `src/full/` (code moves into bridge modules), `catalog/FullOnly*`, `tools/deft-lint/src/full-only.js` |
| HTML home canvas and its customization | `ui/` home canvas parts, `assets/config/home.toml`, parts of `shell.toml` |
| Packaging and hosted-site builds | `workspace/` (`DepStore`, asset packs, `AuthorKey`, `DeftJcs`, `PackageInstaller` site path), `scripts/deft.ts site/verify/keygen`, `scripts/jcs.ts` |
| Lint and verifier as install gates for websites | lint call in the website install path (lint, `AppVerifier`, `VerifyScript`/`VerifyNet` stay for the agent harness) |
| `network` origin declarations and network consent | `data/` `network_consent`, `NetworkLog.kt`, `CspBuilder` widening, lint FL20x network rules, `network.open`/`network.user` capabilities become moot for remote sites |
| Bundled local sample copies | `copyBundledApps`, `assets/deft-apps/` (samples become hosted test sites) |
| Lint rules that fight real websites | FL105 (service workers) and similar; lint stays for agent-made apps only |

## Phases

Each phase ends with `bun scripts/check.ts` green and the APK installable.

1. **One build.** Remove the `dist` dimension; the app is today's full build (keep `app.deft` package id, decide whether to keep `.full`). Code still in place, just one variant. Delete play stubs and flavor checks.
2. **Bridge module system.** Introduce `BridgeModule` + registry in core. Move modules one group at a time into `android/bridge/<group>/` Gradle modules with their manifest fragments and catalog fragments. `build-bridge-docs.ts` merges fragments of included modules. `InstallGate` checks against the build's catalog.
3. **Catalog contract.** Neutral names + `android.*` namespace, availability matrix, `supports()`, typed errors, opaque handles. Update samples, agent docs and lint in the same change (no aliases).
4. **Install any website.** Fetch and parse the W3C manifest (fallback: page title + icon); store an app entry keyed by origin; one WebView profile per origin; load the real origin. Link routing (native app -> Deft app -> fallback browser or Custom Tab), with the launcher holding the default-browser role and a fallback-browser setting. Remove local-origin serving for installed sites.
5. **Unified grants.** Route `onPermissionRequest` and geolocation prompts into the grants table. One consent UI. On every launch, diff the manifest's `deft` member against the stored copy: new capability -> consent again, removed -> revoke.
6. **Injection into remote origins.** Document-start script carries the bridge client and theme vars; bridge listener allow-list = granted origins. Decide what CSP hardening survives on remote sites (theirs, not ours).
7. **Agent apps on a local origin.** Keep `LocalOriginPathHandler` only for agent-authored apps. The harness works as today: same tools, lint, `AppVerifier` and preview runs. Allow service workers.
8. **Background on remote origins.** Headless runner loads the real origin; triggers come from `deft.triggers`.
9. **Minimal launcher.** Replace the HTML home canvas with a native app list + search, themed from TOML. Setup page gains a step that requests the default-browser role (`RoleManager.createRequestRoleIntent(ROLE_BROWSER)`) and, per installed native app that claims web links, a shortcut to its "Open by default" settings (`ACTION_APP_OPEN_BY_DEFAULT_SETTINGS`) to turn off supported links.
10. **Cut the leftovers.** Packaging, signing, network consent, bundled samples. Move samples to the samples Worker as hosted test sites.
11. **Docs and gate.** Rewrite `README.md`, `docs/how-it-works.md`, `docs/writing-apps.md`, `CLAUDE.md`; update `check.ts` steps.

## Decisions

- Build name **Barebone**: app label "Deft Barebone", package id `app.deft.barebone` (debug `app.deft.barebone.debug`), versionNameSuffix `-barebone`. Fresh install next to existing builds.
- Bridge granularity: ~35 Gradle modules, one per group listed above.
- Sites without a `deft` member: install them, no extra note.
- Remote sites get theme vars only; `/_deft/v1/` components stay for agent-made apps.
- High-risk capabilities: consent only, no extra warning.
- Agent harness unchanged, verification tools (lint, `AppVerifier`) kept for it.
- Work on branch `barebone` from `main`; commit after each phase.
- Samples Worker may be deployed without asking again (phase 10).

## Risks

- Grants become the only security boundary for very strong powers (SMS, accessibility, device admin) on arbitrary websites. Consent copy, confirm sheets and revoke must be solid.
- Remote origins can change behaviour after consent; the manifest diff only catches declared changes.
- Background triggers are `DEVICE-UNCHECKED` today.
- Unrelated: three debug receivers are `exported=true` (`DebugVerifyReceiver`, `DebugWidgetReceiver`, `DebugAgentNotifyReceiver`).
