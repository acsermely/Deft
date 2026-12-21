# Bridge improvements (from the Electron / Tauri comparison)

Two changes are worth doing. A third was considered and dropped. Both changes keep the trust model as it is:
the host still checks origin, method, args, manifest and grant on every call.

## 1. Generated TypeScript types for the bridge

**Why:** Tauri apps get typed bindings for their commands. Deft apps call `call('contacts.list', {...})` with
string method names and untyped args, so typos and wrong arg names only show up at runtime as
`unsupported` / `invalid_args`. Types would help human authors (editor autocomplete) and the
on-device agent (it could read one compact file instead of guessing).

**What exists today:**
- `android/app/src/main/assets/agent/bridge-catalog.json`: capabilities -> `methods`, `events`, `risk`, `summary`.
  It has **no argument schemas**.
- `android/app/src/main/java/app/deft/bridge/BridgeArgs.kt`: the real arg schemas, in Kotlin
  (`required`, `stringMax`, `arrayMax`). They hold only names and length caps, no types.
- Arg meaning and behaviour are hand-written in `assets/agent/skills/js-bridge/<group>.md`.
- `scripts/build-bridge-docs.ts` generates the agent docs from the catalog; `scripts/check.ts` runs it with `--check`.

**Plan:**
1. Move arg schemas into `bridge-catalog.json` so there is one source of truth. Per method:
   `args: { name: { type: "string"|"number"|"boolean"|"array"|"object"|"bytes", required?, max? } }`,
   plus an optional `result` shape and per-event payload shapes.
   - Start with `required` and `max` (a straight port of `BridgeArgs.kt`), then add `type` group by group.
   - Make `BridgeArgs` load its schemas from the catalog (`BridgeCatalog` already parses it) instead of the
     Kotlin map. Keep `BridgeArgsTest` green, and add a test that every catalog method has an arg entry.
2. Generate `deft-runtime/v1/bridge.d.ts` from the catalog with a new `--types` output of
   `scripts/build-bridge-docs.ts` (or its own script). It would hold a `DeftMethods` map
   (method -> args -> result), a `DeftEvents` map, and overloads for `call` / `on` / `has` in `bridge.js`.
   Untyped methods fall back to `Record<string, unknown>`.
3. Serve it at `/_deft/v1/bridge.d.ts` so `// @ts-check` + a `/// <reference>` works in app code without a build step.
4. Wire it into `scripts/check.ts` (stale check), and use the same schema to generate the
   `<!-- generated:methods -->` blocks with arg lists, shrinking the hand-written part of the group docs.
5. Agent: point `SKILL.md` / `js-bridge.md` at the types file for exact arg names.
6. Docs: `docs/writing-apps.md` (how to get autocomplete), CLAUDE.md sources-of-truth table
   (catalog -> `BridgeArgs` + `bridge.d.ts`).

**Open questions:**
- Do the result and event shapes belong in the catalog, or do they stay args-only for now? Results are
  much more work and change more often.
- Should deft-lint (FL rules) also check `call('x.y', {...})` literals against the catalog? That would be a
  cheap win once the schema exists.

## 2. A binary channel for bridge payloads

**Why:** Payloads go over postMessage as JSON strings, so bytes travel as base64 strings. That costs about
33% in size, plus encode/decode time on both sides and a full string copy. It caps practical sizes: today's
`stringMax` limits are 6_000 for NFC, 90_000 for USB, 400_000 for MMS/keystore/files.write and 7_000_000
for `files.saveAs`. Electron moves binary data with structured clone and MessagePort transfer.

**What exists today:**
- `DeftJsBridge.kt` sends with `proxy.postMessage(obj.toString())` (strings only) and receives
  JSON strings via `addWebMessageListener`.
- `samples/deft-bridge.js` (`send` / `onMessage`) uses `JSON.stringify` / `JSON.parse` only.
- base64 args/results are used in: files (saveAs, write, read), sms.sendMms, keystore (sign/encrypt/decrypt),
  nfc (transceive, hceRespond, paymentRespond), usb (control/bulk/interrupt), bluetooth serial, media, apps, push.
  Samples that use them: `samples/gallery`, `samples/sms`, `samples/three-tps/lib/bt.js`.
- androidx.webkit is 1.14.0, so `WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER`
  (`WebMessageCompat` with `ArrayBuffer`, `JavaScriptReplyProxy.postMessage(ByteArray)`) is available
  when the device WebView supports it.

**Plan:**
1. Frame format, both directions: one ArrayBuffer message =
   `[u32 header length][UTF-8 JSON header][raw bytes]`. The header is the normal message (`type`, `id`, `method`, args
   without the bytes field) plus `bin: "<argName>"`, which names the arg the bytes fill in. Using one message per
   call means no ordering or pairing problems between a header message and a data message.
2. Host (`DeftJsBridge.onWebMessage`): if `message.type == TYPE_ARRAY_BUFFER`, parse the frame and give
   modules a `ByteArray` arg. Modules read bytes through one helper (`bytesArg(request, "base64")`) that
   accepts either the decoded base64 string or the raw frame bytes, so each module changes in one line.
3. Validation: add a `bytes` max to the arg schema (from item 1, or to `ArgSchema` meanwhile). Same caps
   as today expressed in bytes (base64 max x 3/4). Check the header length and total size before parsing.
   Add a hostile test: oversize, truncated header, header length past the end, non-JSON header.
4. Client (`samples/deft-bridge.js`): if an arg is a `Uint8Array` / `ArrayBuffer`, send a binary frame;
   otherwise keep JSON. Support `call(m, args, { bytes: true })` so results come back as `Uint8Array`
   (host replies with a frame) instead of base64. Feature-detect: `ready` reports `binary: true` when the
   host's WebView supports it; otherwise the client base64-encodes `Uint8Array` args itself, so app code
   works the same on old WebViews.
5. Keep the base64 API working. Existing apps and samples must not break, so `base64` stays a
   valid arg and the default result form.
6. Do the high-volume paths first: `files.read`/`write`/`saveAs`, `usb.*Transfer`, bluetooth serial,
   `sms.sendMms`. Then NFC/keystore (small payloads, low priority).
7. Measure before and after on a device: a 5 MB `files.saveAs` and a USB bulk loop (time, peak memory).
   Add a `DEVICE-UNCHECKED (bridge-binary): ...` note until that's done.
8. Docs: `docs/how-it-works.md` (one line on binary payloads), `docs/writing-apps.md` (pass a
   `Uint8Array`), the agent's `js-bridge/basics.md`.

**Open questions:**
- Events with bytes (USB/BT/NFC reads arriving via `on(...)`): do they get the same frame, chosen per
  subscription? Probably `on(event, fn, { bytes: true })`.
- Raise the caps once base64 is gone (e.g. MMS, files.write)? Decide after measuring.

## Considered and dropped: Tauri's isolation pattern

Tauri can run a sandboxed iframe that checks and rewrites every IPC message before it reaches the core.
It defends against a compromised frontend in a model where the frontend is trusted. In Deft the frontend
is never trusted: the strict CSP (no inline script, no eval, no third-party scripts) and the host-side checks
in `BridgeService.invoke` already cover it. An app-controlled filter layer would add nothing the host doesn't
already enforce.
