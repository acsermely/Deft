# Web Agent parity plan

Goal: the hosted web Agent (`samples/agent/`) builds apps as well as the built-in Agent did. Web-only rule: everything lives in the web app, except what only the platform can do. Gaps found: `todo/agent-port-audit.md`.

Do not deploy, install or commit until the user finishes testing.

## Native (platform) additions

Contract the web Agent codes against:

1. `develop.verify {slug}` → `{ok, findings: [{level: "error"|"warn", source, message, url?, line?}], rendered: {title, text, elements}, tests?: {passed, failed, results: [{name, ok, message?}]}}`
   - Runs the staged app off screen with the same setup as Preview (real origin when installed, throwaway profile, real CSP, bridge with existing grants only). Reuses the built-in `apps.verify` / `apps.test` machinery (`webview/AppVerifier.kt`, `agent/ToolRunner.kt`).
   - Part of `apps.develop`. Read-only for the user's data, so no tap needed.
   - A brand-new (not installed) app runs without the bridge, and its findings say so.
2. `develop.debug {slug, clear?}` → `{entries: [{level, source, message, url?, line?, at}]}`: the per-app console/failed-load ring (`MyAppDebugLog`) that the real host already fills.
3. Preview (`DevelopPreviewActivity`) writes console errors and warnings and failed loads into that same ring, like `WebViewHostActivity` does.
4. Docs: bundled in the web Agent itself (`samples/agent/skills/`, copied from the APK's `assets/agent/skills/**` by `scripts/build-agent-skills.ts`, with an `index.json` of `{path, title, bytes}`), read from its own origin by `docs_read`. The launcher serves no docs route.
5. Real visibility: `foreground.visible` → `{visible}`, plus a `foreground.visibility` event `{visible}`. While a foreground service keeps a page running, the host reports the page as visible to keep timers alive, so the page needs this to know whether the user is really looking.

## Web Agent (`samples/agent/`)

- Instructions: built from the built-in SKILL.md, with the correct manifest shape (`"barebone": 1` + top-level `capabilities`). Tell the model to read the docs index first and the relevant docs before writing UI or bridge code.
- Tools, with the same names, descriptions and parameters as the built-in where they exist:
  - `docs_read` (index or path from the bundled `skills/`)
  - lint appended to every write/edit result
  - `app_verify` (develop.verify)
  - `app_debug` (develop.debug)
  - `web_fetch`, `question` and `notify` in app workspaces too
- Stop rule: verify and fix before telling the user to Apply.
- Turn loop like the built-in:
  - retry and nudge on empty replies, and nudge after writes
  - 80 rounds
  - automatic compaction at 80%, with old tool output pruned and one retry on overflow
  - `max_tokens`, prompt caching (`cache_control`) and `session_id`
- Explain that a brand-new app has no bridge until the first Apply.
- "Agent finished" and "Agent needs you": decide whether the user has left with `foreground.visible` when available, otherwise with focus, and check it before stopping the foreground service.
- Leave out the tools that change the launcher (theme, config, grants, alarms, sessions, undo) for now.
- Bump `?v=` on every change.
