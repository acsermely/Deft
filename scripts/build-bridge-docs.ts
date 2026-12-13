#!/usr/bin/env bun
/**
 * Generates, per build flavor (play, full), the bridge catalog the app reads, the JS bridge docs the on-device
 * agent reads, and the Kotlin shape table, from one source: android/app/bridge/.
 *
 *   bun scripts/build-bridge-docs.ts           rewrite
 *   bun scripts/build-bridge-docs.ts --check   exit 1 if stale or the hand-written prose names an argument
 *                                              or event field the catalog does not have (also run by scripts/check.ts)
 *
 * Source: android/app/bridge/bridge-catalog.json (every capability; `"flavor": "full"` marks one only the full
 * build has, together with its methods and events) and android/app/bridge/js-bridge/<group>.md (hand-written
 * prose; a part between `<!-- full -->` and `<!-- /full -->` lines is kept only for the full build, one between
 * `<!-- play -->` and `<!-- /play -->` only for the play build).
 *
 * Generated into android/app/src/<flavor>/: assets/agent/bridge-catalog.json (the play one has no full-only
 * entry, so the Google Play build never offers them), assets/agent/skills/js-bridge.md (the index, <= 4 KB),
 * assets/agent/skills/js-bridge/<group>.md (the prose with the block between `<!-- generated:methods -->`
 * markers filled in: every method with its arguments and result, every event with its payload; full-only
 * capabilities say "full build only"), and java/app/deft/catalog/BridgeShapes.kt (argument names, required
 * arguments, result fields and event fields, read by BridgeArgs.validate and the apps.verify stub).
 *
 * Shapes in the catalog: `methods.<name>.args` maps each argument to a type, `?` marking an optional one;
 * `methods.<name>.returns` is the result as a short TS-like type; `events.<name>` maps each payload field
 * to a type. A shape lists every key: the bridge rejects any other argument, and a payload has no other field.
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";

const root = resolve(import.meta.dir, "..");
const sourceDir = join(root, "android/app/bridge");
export const sourcePath = join(sourceDir, "bridge-catalog.json");

export type Flavor = "play" | "full";
export const FLAVORS: Flavor[] = ["play", "full"];

export type Capability = { flavor?: string; risk: string; methods: string[]; events: string[]; summary: string };
export type MethodShape = { args: Record<string, string>; returns: string };
export type Catalog = {
  minWebView?: number;
  capabilities: Record<string, Capability>;
  methods: Record<string, MethodShape>;
  events: Record<string, Record<string, string>>;
};

/** The source catalog, full-only entries included. */
export const source = JSON.parse(readFileSync(sourcePath, "utf8")) as Catalog;

/** Capability ids only the full build has. */
export const fullOnly = (cat: Catalog = source): string[] =>
  Object.entries(cat.capabilities).filter(([, c]) => c.flavor === "full").map(([id]) => id);

/** The catalog one flavor ships: play drops full-only capabilities with their methods and events. */
export function forFlavor(flavor: Flavor, cat: Catalog = source): Catalog {
  const drop = flavor === "play" ? new Set(fullOnly(cat)) : new Set<string>();
  const gone = (key: "methods" | "events") => new Set([...drop].flatMap((id) => cat.capabilities[id][key]));
  const goneMethods = gone("methods");
  const goneEvents = gone("events");
  const capabilities: Record<string, Capability> = {};
  for (const [id, c] of Object.entries(cat.capabilities)) {
    if (drop.has(id)) continue;
    const { flavor: _f, ...rest } = c;
    capabilities[id] = rest as Capability;
  }
  return {
    minWebView: cat.minWebView,
    capabilities,
    methods: Object.fromEntries(Object.entries(cat.methods).filter(([m]) => !goneMethods.has(m))),
    events: Object.fromEntries(Object.entries(cat.events).filter(([e]) => !goneEvents.has(e))),
  };
}

/** The play catalog: what the Google Play build offers (sample apps are checked against it). */
export const catalog = forFlavor("play");

/** One-line JSON with spaces, the catalog file's style. */
function inline(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(inline).join(", ")}]`;
  if (v && typeof v === "object") {
    const e = Object.entries(v as Record<string, unknown>);
    return e.length ? `{ ${e.map(([k, x]) => `${JSON.stringify(k)}: ${inline(x)}`).join(", ")} }` : "{}";
  }
  return JSON.stringify(v);
}

export function catalogJson(cat: Catalog): string {
  const section = (o: Record<string, unknown>) =>
    Object.entries(o).map(([k, v]) => `    ${JSON.stringify(k)}: ${inline(v)}`).join(",\n");
  return `{
  "minWebView": ${cat.minWebView ?? 124},
  "capabilities": {
${section(cat.capabilities)}
  },
  "methods": {
${section(cat.methods)}
  },
  "events": {
${section(cat.events)}
  }
}
`;
}

/** Groups of the docs; `caps` lists every capability of both flavors, `whatFull` adds the full-only areas. */
export const GROUPS: { file: string; what: string; whatFull?: string; caps: string[] }[] = [
  { file: "people", what: "contacts", whatFull: "contacts, SMS, calls, call log", caps: ["contacts.read", "contacts.write", "sms.read", "sms.write", "sms.send", "calls.place", "calls.block", "calls.control", "telephony.ussd", "calllog.read", "calllog.write"] },
  { file: "storage", what: "phone files, photos, video, audio", caps: ["files.pick", "files.read", "files.write", "media.read"] },
  { file: "calendar-alerts", what: "calendar, reminders, notifications, tiles, widgets", caps: ["calendar.read", "calendar.write", "alarms", "notifications.post", "tiles", "widgets"] },
  { file: "intents", what: "open links, start other apps, receive shares", caps: ["intents.open", "intents.start", "share.receive"] },
  { file: "device", what: "sensors, camera, mic, screen, torch, volume, speech, keystore, clipboard", caps: ["camera", "microphone", "haptics", "sensors", "system.stats", "display", "torch", "pip", "audio.control", "dnd", "keystore", "speech.tts", "speech.recognize", "clipboard.read", "clipboard.watch", "device.id", "media.drm", "midi", "payments.request"] },
  { file: "connectivity", what: "NFC, USB, Bluetooth, Wi-Fi, local network, internet", caps: ["nfc.read", "nfc.write", "nfc.tech", "nfc.hce", "nfc.hce.payment", "usb", "bluetooth.serial", "bluetooth.ble.central", "bluetooth.ble.peripheral", "net.local", "wifi.scan", "wifi.control", "net.sockets", "network.open", "network.user"] },
  { file: "system", what: "installed apps, accounts, sign-in, passkeys, push", whatFull: "installed apps, usage stats, accounts, sign-in, passkeys, push", caps: ["apps.list", "apps.launch", "usage.read", "accounts.own", "accounts.read", "auth.session", "webauthn", "push"] },
  { file: "special", what: "default roles", whatFull: "notification listener, accessibility, default roles, device admin, call screening", caps: ["notifications.listen", "accessibility", "role.browser", "role.assistant", "device.admin", "calls.screen"] },
  { file: "background", what: "background runs, keep running, media controls, GPS in the background, wallpaper", whatFull: "background runs, keep running, media controls, GPS in the background, geofences, wallpaper, keyboard", caps: ["background", "foreground", "media.session", "location", "location.background", "wallpaper", "ime"] },
  { file: "basics", what: "errors, events, raw bridge, web APIs that are not bridge calls", caps: ["wasm", "storage.large", "web.embed"] },
];

/** The groups as one flavor has them: capabilities it lacks are left out. */
export function groupsFor(cat: Catalog): { file: string; what: string; caps: string[] }[] {
  const full = fullOnly(source).some((id) => cat.capabilities[id]);
  return GROUPS.map((g) => ({
    file: g.file,
    what: full && g.whatFull ? g.whatFull : g.what,
    caps: g.caps.filter((c) => cat.capabilities[c]),
  }));
}

/** Keep the `<!-- <flavor> -->` parts of hand-written prose for [flavor], drop the other flavor's. */
export function resolveFlavor(text: string, flavor: Flavor): string {
  const out: string[] = [];
  let inside: Flavor | null = null;
  for (const line of text.split("\n")) {
    const open = line.match(/^<!-- (play|full) -->$/);
    const close = line.match(/^<!-- \/(play|full) -->$/);
    if (open) {
      if (inside) throw new Error(`nested ${line}`);
      inside = open[1] as Flavor;
      continue;
    }
    if (close) {
      if (inside !== close[1]) throw new Error(`unmatched ${line}`);
      inside = null;
      continue;
    }
    if (inside === null || inside === flavor) out.push(line);
  }
  if (inside) throw new Error(`unclosed <!-- ${inside} -->`);
  return out.join("\n");
}

/** Split [s] at top-level commas (not inside {}, [] or ()). */
export function splitTop(s: string): string[] {
  const out: string[] = [];
  let depth = 0;
  let cur = "";
  for (const ch of s) {
    if ("{[(".includes(ch)) depth++;
    if ("}])".includes(ch)) depth--;
    if (ch === "," && depth === 0) {
      out.push(cur.trim());
      cur = "";
    } else cur += ch;
  }
  if (cur.trim()) out.push(cur.trim());
  return out;
}

const optional = (type: string) => type.endsWith("?");
const bare = (type: string) => (optional(type) ? type.slice(0, -1) : type);

/** `{deviceId, mtu?: number}`: a field's type is shown unless it is a plain string, to keep the docs short. */
export function fieldsText(fields: Record<string, string>): string {
  const parts = Object.entries(fields).map(([k, v]) => `${k}${optional(v) ? "?" : ""}${bare(v) === "string" ? "" : `: ${bare(v)}`}`);
  return parts.length ? `{${parts.join(", ")}}` : "{}";
}

/** Top-level field names of a `returns` type that is one object or an array of objects; null otherwise. */
export function resultFields(returns: string): { fields: string[]; list: boolean } | null {
  const m = returns.trim().match(/^\{(.*)\}(\[\])?$/s);
  if (!m) return null;
  // `{a} | {b}` or `{a}[] | null` are not one object.
  let depth = 0;
  for (const ch of m[1]) {
    if ("{[(".includes(ch)) depth++;
    if ("}])".includes(ch)) depth--;
    if (depth < 0) return null;
  }
  const fields = splitTop(m[1]).map((p) => p.match(/^([A-Za-z_$][\w$]*)/)?.[1]).filter((x): x is string => !!x);
  return { fields, list: !!m[2] };
}

function shapeLines(c: Capability, cat: Catalog): string[] {
  const lines: string[] = [];
  for (const m of c.methods) {
    const s = cat.methods[m];
    if (!s) throw new Error(`method ${m} has no shape in bridge-catalog.json methods`);
    const ret = s.returns === "null" ? "" : ` → \`${s.returns}\``;
    lines.push(`  - \`${m}\` \`${fieldsText(s.args)}\`${ret}`);
  }
  for (const e of c.events) {
    const f = cat.events[e];
    if (!f) throw new Error(`event ${e} has no shape in bridge-catalog.json events`);
    lines.push(`  - event \`${e}\` \`${fieldsText(f)}\``);
  }
  return lines;
}

function methodsLine(id: string, cat: Catalog): string {
  const c = cat.capabilities[id];
  const only = source.capabilities[id]?.flavor === "full" ? ", full build only" : "";
  const head = `- \`${id}\` (${c.risk}${only}): ${c.summary}.`;
  if (!c.methods.length && !c.events.length) return `${head} No bridge method.`;
  return [head, ...shapeLines(c, cat)].join("\n");
}

export function groupBlock(caps: string[], cat: Catalog = catalog): string {
  return [
    "Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.",
    "",
    ...caps.map((id) => methodsLine(id, cat)),
  ].join("\n");
}

export function indexDoc(cat: Catalog = catalog): string {
  const groups = groupsFor(cat);
  const rows = groups.filter((g) => g.file !== "basics")
    .map((g) => `- \`js-bridge/${g.file}\` (${g.what}): ${g.caps.map((c) => `\`${c}\``).join(" ")}`)
    .join("\n");
  const noMethod = groups.find((g) => g.file === "basics")!.caps.map((c) => `\`${c}\``).join(" ");
  return `# Deft JS bridge: index

GENERATED by scripts/build-bridge-docs.ts from android/app/bridge/. Do not edit.
${fullOnly(source).some((id) => cat.capabilities[id]) ? "\nThis is the full build of Deft. Capabilities marked \"full build only\" in the group files are missing from the Google Play build.\n" : ""}
Any question about what the phone can do (features, sensors, data) or any phone call from app code: read this index first, never answer from memory. Find the capability below, then read ONLY that one file: \`skill.read name=js-bridge/<file>\` (exact path, no .md). Errors, events and \`has()\`: \`skill.read name=js-bridge/basics\`.

\`\`\`js
import { ready, call, on, has } from '/_deft/v1/bridge.js';
await ready();
const rows = await call('contacts.list', { limit: 50 });
\`\`\`

## Manifest

Declare each capability the app calls, with a plain-language \`reason\` of 10-140 characters (apps.verify fails otherwise). Ids only from this index. Tracking steps and light:

\`\`\`json
"capabilities": [ { "id": "sensors", "reason": "Show your step count and the light level" } ]
\`\`\`

No phone features: \`"capabilities": []\`. Manifest-only ids with no methods: ${noMethod}.

\`net.fetch\` (HTTPS reads of a feed or API) needs no capability: list its origin in manifest \`network\` and the user allows it on the consent sheet. Declare \`network.user\` only for servers the user adds; \`network.open\` (any HTTPS origin, high risk) only when an app truly needs many origins.

## Capability to file

${rows}
`;
}

/** Replace the generated block of a group file; returns null when the file or its markers are missing. */
export function groupDoc(file: string, current: string, caps: string[], cat: Catalog = catalog): string | null {
  const open = "<!-- generated:methods -->";
  const close = "<!-- /generated -->";
  const a = current.indexOf(open);
  const b = current.indexOf(close);
  if (a < 0 || b < a || !caps.length) return null;
  return `${current.slice(0, a + open.length)}\n${groupBlock(caps, cat)}\n${current.slice(b)}`;
}

const kq = (s: string) => JSON.stringify(s);

/** app/deft/catalog/BridgeShapes.kt: the shapes as Kotlin, for BridgeArgs.validate and the apps.verify stub. */
export function shapesKotlin(cat: Catalog = catalog): string {
  const methods = Object.entries(cat.methods).map(([name, s]) => {
    const args = Object.keys(s.args).join(" ");
    const required = Object.entries(s.args).filter(([, v]) => !optional(v)).map(([k]) => k).join(" ");
    const r = resultFields(s.returns);
    const result = r ? `${kq(r.fields.join(" "))}, ${r.list}` : "null";
    return `        ${kq(name)} to m(${kq(args)}, ${kq(required)}, ${result}),`;
  });
  const events = Object.entries(cat.events).map(([name, f]) => `        ${kq(name)} to e(${kq(Object.keys(f).join(" "))}),`);
  return `// GENERATED by scripts/build-bridge-docs.ts from android/app/bridge/bridge-catalog.json (methods, events). Do not edit.
package app.deft.catalog

/**
 * The shape of every bridge method and event, from bridge-catalog.json. [methods] gives each method's argument
 * names (in catalog order), the ones it requires, and the top-level fields of its result when that is one object
 * or a list of objects ([Method.resultFields] null otherwise). [events] gives each event's payload fields.
 */
object BridgeShapes {
    class Method(val args: List<String>, val required: Set<String>, val resultFields: Set<String>?, val resultList: Boolean)

    private fun words(s: String): List<String> = if (s.isEmpty()) emptyList() else s.split(' ')

    private fun m(args: String, required: String, result: String?, list: Boolean = false) =
        Method(words(args), words(required).toSet(), result?.let { words(it).toSet() }, list)

    private fun e(fields: String): List<String> = words(fields)

    val methods: Map<String, Method> = mapOf(
${methods.join("\n")}
    )

    val events: Map<String, List<String>> = mapOf(
${events.join("\n")}
    )
}
`;
}

/**
 * Argument and field names the hand-written prose of a group file gives in `` `name` `{a, b?}` `` snippets that the
 * catalog does not have for that method or event. A method is named in full or by its last part; a last part
 * that several methods of the group share is checked against all of them.
 */
export function proseMismatches(text: string, caps: string[], cat: Catalog = catalog): string[] {
  const close = "<!-- /generated -->";
  const body = text.includes(close) ? text.slice(text.indexOf(close) + close.length) : text;
  const methods = caps.flatMap((c) => cat.capabilities[c].methods);
  const events = new Set(caps.flatMap((c) => cat.capabilities[c].events));
  const out: string[] = [];
  const re = /`([A-Za-z][\w.]*)`((?:\s*\/\s*`[A-Za-z][\w.]*`)*)\s+`\{([^`]*)\}`/g;
  for (const m of body.matchAll(re)) {
    const names = [m[1], ...[...m[2].matchAll(/`([A-Za-z][\w.]*)`/g)].map((x) => x[1])];
    const known = new Set<string>();
    let matched = false;
    for (const name of names) {
      if (events.has(name) || cat.events[name]) {
        Object.keys(cat.events[name] ?? {}).forEach((k) => known.add(k));
        matched = true;
        continue;
      }
      const hits = cat.methods[name] ? [name] : methods.filter((x) => x.endsWith(`.${name}`));
      for (const h of hits) Object.keys(cat.methods[h].args).forEach((k) => known.add(k));
      if (hits.length) matched = true;
    }
    if (!matched) continue;
    for (const part of splitTop(m[3])) {
      // `importance: min|low` is one key with its values; `text? or base64?` and `base64? | length?` are two keys.
      const keyPart = part.includes(":") ? part.slice(0, part.indexOf(":")) : part;
      for (const alt of keyPart.split(/\s+(?:or|\|)\s+|\s*\|\s*/)) {
        const key = alt.trim().match(/^([A-Za-z_$][\w$]*)/)?.[1];
        if (!key || known.has(key)) continue;
        out.push(`${names.join("/")} {${m[3]}}: "${key}" is not in the catalog shape`);
      }
    }
  }
  return out;
}

/** Generated files and prose problems of one flavor. */
export function flavorOutputs(flavor: Flavor, src: Catalog = source): { files: Record<string, string>; problems: string[] } {
  const cat = forFlavor(flavor, src);
  const known = new Set(Object.keys(src.capabilities));
  const seen = new Set<string>();
  for (const g of GROUPS) for (const c of g.caps) {
    if (!known.has(c)) throw new Error(`group ${g.file}: unknown capability ${c}`);
    if (seen.has(c)) throw new Error(`capability ${c} in two groups`);
    seen.add(c);
  }
  const missing = [...known].filter((c) => !seen.has(c));
  if (missing.length) throw new Error(`capabilities in no group: ${missing.join(", ")}`);
  const listed = new Set(Object.values(cat.capabilities).flatMap((c) => c.methods));
  const listedEvents = new Set(Object.values(cat.capabilities).flatMap((c) => c.events));
  const problems: string[] = [];
  for (const m of Object.keys(cat.methods)) if (!listed.has(m)) problems.push(`${flavor}: methods.${m}: no capability lists it`);
  for (const e of Object.keys(cat.events)) if (!listedEvents.has(e)) problems.push(`${flavor}: events.${e}: no capability lists it`);
  const out = join(root, "android/app/src", flavor);
  const skills = join(out, "assets/agent/skills");
  const files: Record<string, string> = {
    [join(out, "assets/agent/bridge-catalog.json")]: catalogJson(cat),
    [join(skills, "js-bridge.md")]: indexDoc(cat),
    [join(out, "java/app/deft/catalog/BridgeShapes.kt")]: shapesKotlin(cat),
  };
  const prose = readdirSync(join(sourceDir, "js-bridge")).filter((f) => f.endsWith(".md"));
  for (const f of prose) {
    if (!GROUPS.some((g) => `${g.file}.md` === f)) throw new Error(`js-bridge/${f}: not a group in GROUPS`);
  }
  for (const g of groupsFor(cat)) {
    const sourceFile = join(sourceDir, "js-bridge", `${g.file}.md`);
    if (!existsSync(sourceFile)) throw new Error(`${sourceFile}: missing`);
    const text = `<!-- GENERATED from android/app/bridge/js-bridge/${g.file}.md. Do not edit. -->\n${resolveFlavor(readFileSync(sourceFile, "utf8"), flavor)}`;
    const path = join(skills, "js-bridge", `${g.file}.md`);
    if (g.file === "basics") {
      files[path] = text;
      continue;
    }
    const next = groupDoc(g.file, text, g.caps, cat);
    if (next === null) throw new Error(`${sourceFile}: missing generated markers`);
    files[path] = next;
    for (const p of proseMismatches(next, g.caps, cat)) problems.push(`${flavor}: js-bridge/${g.file}.md: ${p}`);
  }
  return { files, problems };
}

/** The full-only ids as Kotlin: one list for both builds (main source set), read by FullOnlyCapabilities. */
export function fullOnlyKotlin(src: Catalog = source): string {
  const ids = fullOnly(src).map((id) => `    ${kq(id)},`);
  return `// GENERATED by scripts/build-bridge-docs.ts from android/app/bridge/bridge-catalog.json ("flavor": "full"). Do not edit.
package app.deft.catalog

/** Capability ids only the full build has. The play build drops them, see [FullOnlyCapabilities]. */
internal val FULL_ONLY_IDS: Set<String> = setOf(
${ids.join("\n")}
)
`;
}

/** The same ids for deft-lint (tools/deft-lint/src/full-only.js), which the lint bundle includes. */
export function fullOnlyJs(src: Catalog = source): string {
  const ids = fullOnly(src).map((id) => `  ${kq(id)},`);
  return `// GENERATED by scripts/build-bridge-docs.ts from android/app/bridge/bridge-catalog.json ("flavor": "full"). Do not edit.
export const FULL_ONLY_CAPABILITIES = new Set([
${ids.join("\n")}
]);
`;
}

/** Every generated file of both flavors, and the flavor-independent ones. */
export function outputs(src: Catalog = source): { files: Record<string, string>; problems: string[] } {
  const files: Record<string, string> = {
    [join(root, "android/app/src/main/java/app/deft/catalog/FullOnlyIds.kt")]: fullOnlyKotlin(src),
    [join(root, "tools/deft-lint/src/full-only.js")]: fullOnlyJs(src),
  };
  const problems: string[] = [];
  for (const flavor of FLAVORS) {
    const o = flavorOutputs(flavor, src);
    Object.assign(files, o.files);
    problems.push(...o.problems);
  }
  return { files, problems };
}

if (import.meta.main) {
  const check = process.argv.includes("--check");
  let stale = 0;
  const { files, problems } = outputs();
  for (const [path, text] of Object.entries(files)) {
    const current = existsSync(path) ? readFileSync(path, "utf8") : null;
    if (current === text) continue;
    if (check) {
      stale++;
      console.error(`stale: ${path.slice(root.length + 1)}`);
    } else {
      mkdirSync(dirname(path), { recursive: true });
      writeFileSync(path, text);
      console.log(`wrote ${path.slice(root.length + 1)}`);
    }
  }
  for (const p of problems) console.error(p);
  if (stale || problems.length) process.exit(1);
}
