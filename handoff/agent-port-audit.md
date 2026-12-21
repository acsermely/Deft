# Agent port audit: native Kotlin agent vs hosted web agent

Scope: read-only comparison of (1) native agent `android/app/src/main/java/app/barebone/agent/` + `assets/agent/` and (2) hosted web agent `samples/agent/` over `apps.develop` (`android/bridge/develop/`).
Short names: N = native, W = web. Paths are relative to the repo root. "Proven" = read in code. "Guess" = inferred, not run.

Important context found while auditing:
- The launcher's agent bar still opens `AgentActivity` (HomeActivity.kt:172-174, 256). Its bundled page `android/app/src/main/assets/agent-app/` is backed by the NATIVE `AgentSession`/`AgentHarness` (AgentBridge.kt:83-122). So the native kernel is still in the APK and still works. The old Compose panel (`ui/agent/AgentPanel.kt`, `AgentModelMenu.kt`, `AgentSessionBar.kt`, `AgentSignIn.kt`, and the Dashboard) is deleted in the working tree.
- `samples/agent/` is a SEPARATE hosted app (own harness, own prompt, own tools). It is the "new web agent" this report covers. If the user's screen showed the bundled `agent-app` page instead, most tool/prompt findings below do not apply to it (it uses the native tools) and only UI items do. I could not tell which was on screen.
- `samples/agent/` is untracked (new), so nothing there was ever in HEAD.

## Top 10 worst items

1. W has NO runtime feedback loop at all: no `apps.verify`, `apps.test`, `apps.debug`, `apps.eval`, `apps.preview` steps, `net.test`. Only a manual `app_lint`. The prompt itself says lint passing does not prove the app works, then gives the model nothing to prove it with. (develop-tools.js:10-20 vs AgentTools.kt:176-253)
2. W prompt tells the model the WRONG manifest shape: capabilities inside a `"barebone": {capabilities:[...]}` member (app-prompt.js:13). The agent-made app manifest needs `"barebone": 1` and top-level `capabilities` (BareboneManifest.kt:114,129; scaffold in MyAppsStore.kt:39-52). Following the prompt makes the manifest refuse to stage or drop all capabilities. Proven.
3. W cannot read any docs: no `skill.read`, no design skill (templates, components, tokens, recipes, 180 KB), no js-bridge docs (124 KB), no `cdn.md`, no `runtime.md`. app-prompt.js:18 says so ("You cannot read it from here"). It is ~20 lines vs a 104-line SKILL.md plus 41 skill files. The model must guess capability ids, bridge methods, component markup and runtime API. Biggest cause of worse apps. Proven.
4. W has no lint-on-write. N appends lint findings to every `files.write`/`files.edit` result (AgentTools.kt:881,891,1069-1078). W's `app_write`/`app_edit` return only "Created/Updated ... staged" (develop-tools.js:52-63), so errors are seen only if the model remembers to call `app_lint`. Proven.
5. W turn loop ends silently on an empty model reply. N has empty-reply retry, "keep working" nudge, after-write nudge, empty-continue prompts (AgentHarness.kt:277-355, 727-735). W: an empty reply is popped and `runTurn` returns null (harness.js:164-167). The configured default (GLM Flash, effort minimal) is the kind of model that does this. Proven code; likelihood is a guess.
6. W only allows 25 model rounds per turn (harness.js:67) vs N 80 (AgentHarness.kt:727). A real app build (write several files, lint, fix, repeat) hits the cap and stops with "Say continue". Proven.
7. W has no automatic compaction and no context-overflow recovery: compaction is a manual button (run.js:303; sheets.js:124), and an overflow just shows an error telling the user to compact (api.js:25). N compacts at 80% every round, prunes old tool bodies by token budget, and retries once on overflow (AgentContext.kt:31,89; AgentHarness.kt:263,291). W compaction also serializes the whole old transcript unbounded (harness.js:183), so it can itself overflow. Proven.
8. W's app workspace has no web access, no `question`, no `notify`: `DEV_TOOLS` has only app_files/read/grep/glob/write/edit/delete/diff/lint (develop-tools.js:10-20). `web_fetch` exists only in the Home (files) toolset (tools.js:45). The model can't read an API doc or test an endpoint (N: `web.fetch`, `net.test`, scratch files). Proven.
9. W sends a much weaker request: no `max_tokens`, no `session_id`/`x-session-id`, no `cache_control` on tools, no `provider.sort=throughput` ("fast"), no `tool_choice` (api.js:58-60 vs AgentChatApi.kt:79-95,105-113). N default is `fast=true`, `max_tokens=16384` (assets/config/agent.toml). Result: more latency, no prompt caching, provider-default output cap that can truncate big file writes. Proven; effect size is a guess.
10. W's "Home" workspace is a different product (documents/file assistant on shared folders). N Home supervised tabs and built widgets/tools/custom tools, configured the launcher (config/theme/grants/alarms/intents/android settings), and created new apps with a prompt hand-off. None of that exists in W. Proven.

## Full table

Severity: H = hurts app quality or correctness, M = medium, L = low. Evidence: P = proven by code, G = guess/inference.

### A. System prompt and instructions

| # | Item | Native (file:line) | Web (file:line) | Sev | Ev |
|---|---|---|---|---|---|
| A1 | Prompt size and content: N prompt is SKILL.md (104 lines: routing, config, widget/tool recipes, verify discipline, custom tools, special access, tools list). W prompt is ~20 lines. | `assets/agent/SKILL.md:1-104`; loaded at AgentHarness.kt:602-612 | `samples/agent/app-prompt.js:3-20` | H | P |
| A2 | Wrong manifest instruction in W: capabilities in a `barebone` member. Real format: `"barebone":1` + top-level `capabilities`. | N manifest example SKILL.md (`{ "barebone": 1, "id": ..., "capabilities": [] }`); parser BareboneManifest.kt:114,129; scaffold MyAppsStore.kt:39-52 | app-prompt.js:13 | H | P |
| A3 | Design system skill unreachable. N "Before ANY write of HTML/CSS/JS: skill.read barebone-design", then one of 6 templates, tokens, components (screens.md etc.), recipes (widgets, tools, web), motion, icons, lint rules. W: one paragraph of rules and a list of template names it cannot open. | SKILL.md:5-7; `assets/agent/skills/barebone-design/` (SKILL.md, templates/*.html, references/*) | app-prompt.js:16-18 | H | P |
| A4 | js-bridge docs unreachable. N reads the index then the one group file (people, storage, device, connectivity, intents, system, background, calendar-alerts, special, basics) with exact methods, args, events and capability ids. W has one example `call('files.read', ...)` and "Never invent bridge methods" with no list. The manifest refusal for an unknown id gives no list either. | SKILL.md:5,9; `assets/agent/skills/js-bridge.md`, `js-bridge/*.md`; readSkill AgentTools.kt:969 | app-prompt.js:13-14 | H | P |
| A5 | Runtime API docs missing: `core.js` signals/computed/effect, `events.js` scope, `route.js` routes/go, `store.js` options, `app.js` back/toast/confirm/prompt, `test.js`, `index.js`, `elements.js`, `motion.js`, `bb-icon`. W names only `html, render, repeat`, `toast, confirm, prompt`, `store()`. | `assets/agent/skills/runtime.md`; `barebone-design/references/runtime-api.md` | app-prompt.js:14,16 | H | P |
| A6 | `cdn.md` rules missing (pin versions, ES module builds only, esm.sh for bare imports, https only, offline caveat). W says only "pinned https CDN module URLs". Likely bad imports (UMD, bare specifiers). | `assets/agent/skills/cdn.md` | app-prompt.js:14 | M | P |
| A7 | Routing rules missing: widget cards with live data (`purpose:"widget"`), agent tools (`purpose:"tools"`, tool-app template), web/sharing recipe, special-access warning, "ask before you build" for roles/DND/wallpaper. | SKILL.md:5-8, "Where does it go?", "Custom tools", "Special access" | none | M | P |
| A8 | "Every button must have a handler / check each action is wired; green lint is not proof" present in both, but N pairs it with `apps.verify` steps and click smoke test; W has only the sentence. | SKILL.md:12; AgentTools.kt:176 | app-prompt.js:9 | M | P |
| A9 | W prompt says the bridge "exists only on the real app, not in Preview". The `develop.preview` doc says Preview has `window.barebone` with the app's existing grants. Contradiction, and it discourages the model from writing bridge code it could check. | n/a | app-prompt.js:14 vs `android/bridge/develop/js-bridge/develop.md` (develop.preview paragraph) | M | P |
| A10 | Anti-skimming guard missing: "skill text can be trimmed; re-read only that file with offset"; checkpoint keeps the list of skills read. | SKILL.md:10; AgentContext.kt:181-192, 308 | n/a | L | P |
| A11 | No status/context lines: N adds a workspace line (+ `MyAppDebugLog.hint` for the app) and, for Home, a live tabs status line. W has only the slug in the prompt. | AgentHarness.kt:602-612; AgentContext.kt:334-345 | app-prompt.js:3 | L | P |
| A12 | W prompt duplicates the date only; N omits it. Neutral. | - | app-prompt.js:20 | - | P |

### B. Tools (names, descriptions, params)

| # | Item | Native | Web | Sev | Ev |
|---|---|---|---|---|---|
| B1 | `apps.verify`: hidden WebView load, console errors/warnings, failed loads, safe-area warnings, blind click smoke test, `steps` DSL (click/type/scroll/emit/assert/replay, 40 steps, 12 s), fake `bridge` replies with schema checks, real `net.fetch`, lint merged into the verdict (FAIL / NOT CLEAN / PASS). | AgentTools.kt:176-209, 925, 1081-1099 | none | H | P |
| B2 | `apps.test`: runs `*.test.js` with `test.js` asserts (`assert.bytes`, etc.). | AgentTools.kt:209-231, 926 | none | H | P |
| B3 | `apps.debug` / `apps.debug.clear`: console + failed loads from the last Preview. W's `develop.preview` is a user-only screen that returns `{shown}` only; the model never sees console errors from a Preview. | AgentTools.kt:257-275, 927 | develop.js:74 (`previewNow` UI only); catalog `develop.preview` returns `{shown}` | H | P |
| B4 | `apps.preview` (real bridge, `ask`/`listen` steps, recordings in `scratch/preview/run-N.txt`) and `apps.eval` (run JS in the live preview). | AgentTools.kt:231-257 | none (by design "no preview tool", develop-tools.js:1-3) | H | P |
| B5 | `net.test` (GET/HEAD real response shape of an API an app will call). | AgentTools.kt:~385-399, 968 | none | M | P |
| B6 | `web.fetch` with saving to `scratch/fetch/...`, receipts/outlines, refresh flag, consent gate. W has `web_fetch` only in the Home toolset, not in app workspaces. No scratch, no search over a fetched page, 12-30 KB inline. | AgentTools.kt:~370-384, 967; ScratchFiles.kt | tools.js:45 (Home only); web.js:15-24; `toolsFor` tools.js:51 | H | P |
| B7 | `skill.read` and `components.list`/`components.read` (bundled docs and recipes). | AgentTools.kt:168-176, 410-419, 969 | none | H | P |
| B8 | `question` (multiple choice to the user). W app workspace has no ask tool except Home's `pick_folder`/`copy_to_clipboard` (not in DEV_TOOLS). | AgentTools.kt:420-435 | tools.js:44,47 (Home only) | M | P |
| B9 | File tools: N `files.read` has `line`/`offset`(bytes)/`limit`, UNTRUSTED header, scratch reads; `files.grep` is case-insensitive Java regex with default 2 context, glob, context up to 20; `files.edit` fixed old/new. W's `app_read/grep/glob/edit` are fine and arguably richer (regex flag, ignore_case, max_results, `replace_all`). Roughly equal; W lacks `files.list` with trailing-slash dirs (has `app_files` with state) | AgentTools.kt:330-368 | develop-tools.js:11-17 | - | P |
| B10 | `history.undo` (restore previous bytes). W uses staging + `app_diff`/Discard instead, so undo of a single write is not possible (only discard all or re-edit). | AgentTools.kt:352-358 | develop-tools.js:18 (diff only); discard is UI-only (develop.js:76) | L | P |
| B11 | Home-only tools missing in W: `apps.list`, `apps.create` (purpose app/widget/tools, prompt hand-off), `sessions.list/read/open/propose`. W covers only "create empty app" via the UI sheet. | AgentTools.kt:167,257-330; AgentTabRules.kt:10-17 | view-workspaces.js; develop.js:23 (`create`) | M | P |
| B12 | Config and system tools missing in W: `config.list/read/write/reset`, `theme.list/set`, `webapps.list/grants/uninstall`, `grants.set`, `alarms.schedule`, `notifications.post` (as a tool), `android.intents.open`, `system.androidSettings`. | AgentTools.kt:84-165, 440-450 | none in app or Home toolsets (only `notify`) | M | P |
| B13 | Custom tools: apps can declare tools the agent calls (`CustomTools`, `refreshCustomTools` each round). Absent in W. | CustomTools.kt; AgentHarness.kt:~245 | none | M | P |
| B14 | Lint tool exists in both. W's `app_lint` runs the SAME engine and `app` profile (LauncherDevelop.kt:118-122; DevelopModule.kt:335) so rules match. Gap is only that it is never run automatically (see C1). | `BareboneLintEngine.run(..., "app")` AgentTools.kt:1073 | develop-tools.js:75-79 | - | P |
| B15 | Tool descriptions: W's are short but accurate. N's carry the usage doctrine inside the description (what a pass proves, how to write steps, limits). W descriptions carry none of this because the tools don't exist. | AgentTools.kt:176-253 | develop-tools.js:10-20 | M | P |
| B16 | Tools sorted by name before sending (stable prefix for caching) in N. W sends in declaration order; fine, but see D-api for missing cache control. | AgentHarness.kt:32-35 | tools.js:53 | L | P |

### C. Feedback loops and self-checks

| # | Item | Native | Web | Sev | Ev |
|---|---|---|---|---|---|
| C1 | Auto-lint after each write/edit with the diagnostics appended (and lint counts logged). | AgentTools.kt:881,891,1069-1078,1296,1302 | develop-tools.js:52-63 returns text without lint | H | P |
| C2 | Lint + runtime verify combined into one verdict whose first line cannot be misread (FAIL / NOT CLEAN / PASS + what the pass proves). | AgentTools.kt:1080-1099, 1469 | `app_lint` alone: "Lint clean" (develop-tools.js:77) can read as success of the app | H | P |
| C3 | Same-finding repeat guard: note on 2nd identical result, stop on 4th ("your fix missed"). | RepeatGuard.kt:1-48; AgentHarness.kt:254, 343-352 | none (only the 25-round cap) | M | P |
| C4 | "Before you stop" rule: N SKILL says to verify after HTML/CSS/JS change, debug after Preview, fix FL diagnostics before stopping. W says "call app_lint and fix every error before you stop" but nothing enforces it; the model can stop with errors (no stop rule in loop). Apply screen shows lint but does not block errors (DevelopModule.kt:413-420 only lists findings; DevelopModule.kt:338-346). | SKILL.md ("My-apps" section) | app-prompt.js:9; harness.js:167 | M | P |
| C5 | Screenshot/DOM view for the model: neither has screenshots. N has DOM `assert`/click steps in verify; W has nothing. | AgentTools.kt:176-209 | none | H | P |
| C6 | Real-device evidence (recordings, `listen`, `replay` events into verify). | AgentTools.kt:231-257, ScratchFiles.kt | none | M | P |
| C7 | Suppression tracking (`bb-allow FLxxx: reason`) and lint-gaming detection logged. | AgentTools.kt:~1103-1115 | none | L | P |
| C8 | Device-data consent: before an app that can read personal data gets verified/previewed, the user is asked whether to share it with the AI provider. W has no such step (it never runs the app, so it also never reads app data, but it can no longer do those checks). | DeviceDataConsent.kt; AgentHarness.kt:~385-410 | none | L | P |

### D. Turn loop, API and context

| # | Item | Native | Web | Sev | Ev |
|---|---|---|---|---|---|
| D1 | Max rounds per turn: 80 vs 25. | AgentHarness.kt:727 | harness.js:67 | H | P |
| D2 | Empty-reply handling (retry on empty `tool_calls`, keep-working nudge after read-only turn, after-write nudge, continue prompts for `length`). W: empty reply ends the turn with no text and no error. | AgentHarness.kt:277-355, 727-742; AgentChatApi.kt:170-176 | harness.js:162-167 | H | P |
| D3 | Auto compaction at 80% of window and per-round proactive check; prune old tool bodies by token budget (keep 25% of window, min 12k); W trims tool output older than the last 2 rounds to 1500 chars and never compacts by itself. | AgentContext.kt:25-31,78-89,212-256; AgentHarness.kt:263,534-540 | harness.js:84-86, 93-112; run.js:303 | H | P |
| D4 | Context overflow: N catches 413/overflow, compacts once and retries. W surfaces an error. | AgentChatApi.kt:130-135; AgentHarness.kt:291-312 | api.js:25 | H | P |
| D5 | Compaction quality: N keeps the last ~8k tokens verbatim, uses a structured checkpoint prompt (goal, blocked, next move, relevant files...), carries the list of skills read, falls back to a serialized transcript if over budget. W summarises everything before the second-to-last user turn in <400 words from a transcript clipped at 1500 chars/message but with no total cap, and it drops tool-call structure. | AgentContext.kt:114-132,260-330; AgentHarness.kt:610-680 | harness.js:178-190 | M | P |
| D6 | Context accounting: N = max(provider prompt tokens, local estimate incl. tools and images/PDFs). W = last `prompt_tokens` only (0 before first reply, reset to 0 after compact, so the % meter lies right after compaction). | AgentHarness.kt:168-172; AgentContext.kt:42-76 | harness.js:141-145,192 | L | P |
| D7 | Request params: `max_tokens`, `session_id` + `x-session-id`, `cache_control: ephemeral` on last tool, `tool_choice`, `provider.sort=throughput` when `fast`. W sends none of them. Prompt caching and sticky routing are lost on every round; no output cap control. | AgentChatApi.kt:79-95,105-113; agent.toml | api.js:58-60,66-68 | M | P (effect G) |
| D8 | Retries: N 4 attempts on 408/409/425/429/5xx with Retry-After; W 3 retries on 429/5xx/network, only before first byte. Comparable. N additionally maps 413 and overflow strings. | AgentChatApi.kt:383-390 | api.js:4,61-87 | L | P |
| D9 | Mid-stream failure: N throws non-retryable and surfaces; W same ("connection dropped"). Equal. | - | api.js:109-113 | - | P |
| D10 | Tool-result truncation: N truncates at 16 KB / 2000 lines, writes the full output to `scratch/tool-out/<id>` and tells the model how to grep it. W cuts at 14 KB (8 KB for listings) and the rest is gone. | AgentContext.kt:13-14,134-179; AgentHarness.kt:~555-565; ScratchFiles.kt | fs-tools.js:88,91; harness.js:64 | M | P |
| D11 | Stop after a handoff / "stuck" turn handling; skipped sibling calls get explicit results so history stays valid. W has no handoff concept. | AgentHarness.kt:343-352,545-547 | harness.js:168-171 | L | P |
| D12 | Parallel tool calls: both run calls sequentially. Equal. W continues remaining calls after Stop is hit only via the `aborted` check after the loop (harness.js:172); N checks per call. Minor. | AgentHarness.kt:~318-345 | harness.js:168-172 | L | P |
| D13 | Malformed tool JSON: N falls back to `{}` and logs; W replies "arguments were not valid JSON" (fine). `finish_reason: length` mid-tool-call (large `app_write`) with no `max_tokens` set could cut a file; model only sees invalid JSON. | AgentChatApi.kt:164-170 | harness.js:119-121 | M | G |
| D14 | Reasoning/effort: both send `reasoning.effort`, default minimal. Equal. W has no per-config `fast`. | agent.toml | models.js:128-129 | - | P |
| D15 | Session event log (every turn: tokens, cache, tool bytes, lint counts, verify green, nudges) used for diagnosing quality. W has none. | AgentLog.kt | none | L | P |
| D16 | Background survival: W relies on a page in a WebView plus `foreground.start`; if the page is frozen/killed while hidden the turn dies. N runs in-process in a service-scoped object. | AgentSession.kt (process-level object) | run.js:230-235 | M | G (DEVICE-UNCHECKED) |

### E. Apply, preview, approvals, workspaces

| # | Item | Native | Web | Sev | Ev |
|---|---|---|---|---|---|
| E1 | Native app-tab edits write LIVE immediately (with `history.undo`); W stages and applies through a launcher screen (diff + lint + new capabilities). W's model is safer and not a regression, but the agent cannot see the app run until the user applies/previews. | AgentTools.kt:874-895 | develop-tools.js:1-3; DevelopModule.kt:400-430 | - | P |
| E2 | The user must tap Preview/Apply for every look; the model is never told the outcome of Preview (opened? loaded? errors?). It can't iterate on what the user saw. | PreviewRun.kt; AgentHarness.kt:215-235 | develop.js:74 | H | P |
| E3 | Scaffold for new apps is the same minimal `index.html`/`app.css`/`main.js` on both sides (not a design template). N compensates by forcing a template read; W cannot read templates, so new apps start from the bare scaffold and must be rebuilt from memory into `bb-app`/`bb-scroll`/motion.js/modulepreload structure. | MyAppsStore.kt:39-110; SKILL.md:5-7 | develop.js:23; LauncherDevelop.kt:75-79 | H | P |
| E4 | No native "Apply card" flow for `apps.create` from Home with a hand-off prompt that opens a new tab with the brief in the input box. | AgentTools.kt:257-269; AgentHarness.kt:545-547 | view-workspaces.js (user creates by name) | M | P |
| E5 | Import of old apps: W has `develop.import` from `Documents/myapps` and All-files access flow; N used shared-folder import in the panel. Equal-ish; in W the `importAccess` gate can fail on builds without phone folders (`available:false`). | AgentPanel.kt (HEAD) `openShared`, line 293 | view-workspaces.js:55-100; develop.js:25-27 | L | P |
| E6 | Manifest edits: W refuses an invalid manifest at write (good, `develop.write` calls InstallGate) but the error is not paired with the list of valid ids (see A4). N `registerAfterChange` refreshes the app row after a manifest edit. | AgentTools.kt:71-76 | DevelopModule (checkManifest); LauncherDevelop.kt:172-181 | M | P |
| E7 | Capability "reason 10-140 chars" rule present in both (W in prompt, N in SKILL.md). Equal. | SKILL.md:9 | app-prompt.js:13 | - | P |
| E8 | Approvals: W Home asks per write unless "allow for this chat" (harness.js:124-128), a good flow, but app workspaces never ask (staged). N asked via Apply cards for non-file writes. Different, not worse. | AgentHarness.kt:370-420 | harness.js:124-134; view-pending.js | - | P |

### F. Attachments, images, voice, models, sessions

| # | Item | Native | Web | Sev | Ev |
|---|---|---|---|---|---|
| F1 | PDF attachments sent as file parts (and token-estimated). W accepts only images and text files; a PDF is read as text by `file.text()` (garbage). | AgentAttachments.kt:42,92,132; AgentContext.kt:35-36,55 | attach.js:41-47 | M | P |
| F2 | Image handling: both downscale to JPEG; W max edge 1280, keeps thumb; both note when model has no vision. Equal. W re-checks vision per request only via a local registry (default `vision:false` for any model not in the catalog, harness.js:105 + models.js:142), so a vision model picked before the catalog loads gets its images stripped. | AgentImages.kt | attach.js:6-21; models.js:142 | L | P |
| F3 | Model list/picker: W is richer (live OpenRouter catalog, prices, recent). N had a fixed 3. Improvement. | AgentModelChoices.kt | models.js:122-198 | - | P |
| F4 | Sign-in: N native OpenRouter PKCE (OpenRouterAuth/SignIn); W uses `auth.session` + keystore. Parity assumed; DEVICE-UNCHECKED. | OpenRouterSignIn.kt | signin.js, keys.js | L | G |
| F5 | Free-tier training note and default model by account tier (`defaultFor(freeTier)`). W has the note but default model is always GLM Flash. | AgentModelChoices.kt:27-28 | models.js:119-125,132 | L | P |
| F6 | Sessions: N persists per-workspace sessions with metadata (AgentSessionStore), restores history with a rebuilt system prompt so SKILL updates reach old chats. W stores chats in IndexedDB with no system message in history (rebuilt each request, so also gets updates). Equal. W chats keep `contextTokens` but old chats keep stale stubs. | AgentSessionStore.kt; AgentHarness.kt:148-159 | state.js, db.js; harness.js:111 | - | P |
| F7 | Home supervision of other tabs (`sessions.*`, tab states idle/working/needs_apply/suggestion, proposals, unread badges). Absent in W except workspace tabs and the staged bar. | AgentTabRules.kt:70-87 | view-workspaces.js, view-proposal.js | M | P |
| F8 | Notifications: N `AgentNotify` (with Apply deep link, screen-shown suppression, channel); W posts via bridge when hidden (run.js:226-228,242,275) with a fixed id, no deep link target. | AgentNotify.kt | run.js:226-277 | L | P |
| F9 | Voice dictation: both (N AgentDictation; W `speech.recognize`). Equal. | AgentDictation.kt | composer.js:36-68 | - | P |

### G. UX regressions visible in code

| # | Item | Native (old Compose panel, HEAD) | Web | Sev | Ev |
|---|---|---|---|---|---|
| G1 | Live Preview slides over the chat, opened by the agent itself (`apps.preview`/`apps.eval`) and handed back when it answers. W: separate full-screen Preview activity only on user tap, closes on Back. | `ui/agent/AgentPanel.kt` (HEAD) 544-600; PreviewLink | view-proposal.js:22; develop.js:74 | M | P |
| G2 | Tool-progress lines ("apps.verify · slug", "needs Apply", "applied") shown in the transcript. W shows tool rows in the chat view (view-chat.js) but with fewer states because there are fewer tools. | AgentHarness.kt:600-620 (`toolHint`) | view-chat.js | L | G |
| G3 | Question step UI (multi-choice) inside the panel. W app workspace has no question. | AgentPanel.kt:1476 `AgentQuestionStep` | none in DEV_TOOLS | M | P |
| G4 | Native had Undo of last change; W only Discard-all in the proposal bar. | AgentTools.kt:352-358 | view-proposal.js:16-24 | L | P |
| G5 | "Apply these changes?" card summarised pending writes including device-data consent. W shows the platform Apply screen (diff, lint, capabilities) which is richer for file changes. | AgentPanel.kt:883-907 | DevelopApplyActivity.kt | - | P |
| G6 | Stale-cache risk: W modules are served with `?v=15` and the Worker caches non-HTML for 7 days (CLAUDE.md). Any prompt or tool fix requires bumping every `?v=` and a cache purge before phones see it. N ships the prompt in the APK. | AgentHarness.kt:602 | samples/agent/index.html comment; workers/samples.js | M | P |
| G7 | W agent text prompt/tools live on a public website (`*.app.acsermely.hu`); N's prompt is private in the APK. Anyone can read or mimic it. | assets/agent/SKILL.md | samples/agent/app-prompt.js | L | P |
| G8 | Mock files left in the bundled page (`agent-app/mock.js`, `mock-data.js`, 340 lines) - check they are not loaded in release. | n/a | `android/app/src/main/assets/agent-app/mock*.js` | L | G |

## Root-cause summary

The port moved the chat UI and file staging to the web but copied only a ~20-line essence of the instructions and none of the verification stack. The model now has: no docs, a wrong manifest shape in the prompt, no auto-lint, no run/verify/test/debug, no web access in app workspaces, a quarter of the rounds, no empty-reply recovery, and no automatic context management. Each of these existed in the native agent and was the reason it produced good apps.

## Not checked

- I did not run anything (no build, device or browser). Behaviour claims about GLM Flash returning empty replies, WebView backgrounding and effect of missing `cache_control` are inferences.
- `ui/agent/AgentMyAppPreview.kt`, `PreviewLink.kt`, `PreviewHostSurface.kt` still exist in the tree; I did not check whether anything still calls them now that the Compose panel is gone.
- Whether the agent bar opens the bundled page (native-backed) or the hosted `samples/agent` is a deployment question; code shows the bar opens `AgentActivity`.
