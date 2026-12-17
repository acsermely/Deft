#!/usr/bin/env bun
/**
 * Generates the bridge catalog the app reads, the JS bridge docs the on-device agent reads, and the Kotlin shape
 * tables, from the bridge modules of the build.
 *
 *   bun scripts/build-bridge-docs.ts           rewrite
 *   bun scripts/build-bridge-docs.ts --check   exit 1 if stale or the hand-written prose names an argument
 *                                              or event field the catalog does not have (also run by scripts/check.ts)
 *
 * The composition: android/app/bridge/modules.txt lists the bridge modules the app contains, one name per line
 * (android/app/build.gradle.kts reads the same file for its `implementation(project(":bridge:<name>"))` lines);
 * `core` is always in. Only those modules count: a module that is not listed adds nothing to the catalog or the docs.
 *
 * Source, per module android/bridge/<name>/:
 *   catalog.json      its capabilities (each names the doc file its prose goes to in `doc`), their methods and events.
 *   js-bridge/<name>.md  its hand-written prose: bullets, in sections `<!-- doc: <file> -->` (the doc file they belong to).
 * and, shared by the app: android/app/bridge/js-bridge/<file>.md, the head of each doc file, with a
 * `<!-- prose: a b c -->` marker where the modules' bullets go (named modules first, in that order).
 *
 * Generated into android/app/src/main/: assets/agent/bridge-catalog.json (the merged catalog), assets/agent/skills/js-bridge.md
 * (the index, <= 4 KB), assets/agent/skills/js-bridge/<file>.md (the head, the block between `<!-- generated:methods -->`
 * markers filled in with every method (arguments, result) and event (payload) of the capabilities in that file, then the
 * bullets). Generated into each module: src/main/java/app/barebone/bridge/gen/<Name>Catalog.kt, the module's catalog as
 * Kotlin (capability -> methods and events, argument names, required arguments, result fields, event fields), which its
 * provider hands to BridgeModules; BridgeArgs.validate, BridgeCatalog and the apps.verify stub read the merged result.
 *
 * Shapes in the catalog: `methods.<name>.args` maps each argument to a type, `?` marking an optional one;
 * `methods.<name>.returns` is the result as a short TS-like type; `events.<name>.payload` maps each payload field
 * to a type. A shape lists every key: the bridge rejects any other argument, and a payload has no other field.
 *
 * Availability: every method and event carries `platforms`, one boolean per platform (`android`, `ios`, `linux`,
 * `windows`, `macos`); a platform left out is unknown and counts as absent. The catalog describes the contract, so
 * other hosts can implement it later; the modules here are the Android host, so `android` must be true (--check
 * fails otherwise). `barebone.supports(id)` answers from the build's catalog.
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";

const root = resolve(import.meta.dir, "..");
const bridgeDir = join(root, "android/bridge");
export const modulesFile = join(root, "android/app/bridge/modules.txt");
const docHeadDir = join(root, "android/app/bridge/js-bridge");

export type Capability = { kind?: string; risk: string; methods: string[]; events: string[]; summary: string; doc?: string };
/** Where a method or event exists: one flag per platform; a platform left out is unknown (treated as absent). */
export type Platforms = Partial<Record<Platform, boolean>>;
export const PLATFORMS = ["android", "ios", "linux", "windows", "macos"] as const;
export type Platform = (typeof PLATFORMS)[number];
export type MethodShape = { args: Record<string, string>; returns: string; platforms: Platforms };
export type Catalog = {
  minWebView?: number;
  capabilities: Record<string, Capability>;
  methods: Record<string, MethodShape>;
  /** Event name -> payload field -> type (in catalog.json each event is `{payload, platforms}`). */
  events: Record<string, Record<string, string>>;
  /** Event name -> where it exists. */
  eventPlatforms?: Record<string, Platforms>;
  /** capability id -> the doc file its prose goes to (from each capability's `doc`). */
  docs?: Record<string, string>;
};

/** The bridge modules of the build: `core` and the names in modules.txt. */
export function moduleNames(file = modulesFile): string[] {
  const listed = readFileSync(file, "utf8")
    .split("\n")
    .map((l) => l.replace(/#.*/, "").trim())
    .filter(Boolean);
  const unknown = listed.filter((m) => !existsSync(join(bridgeDir, m, "catalog.json")));
  if (unknown.length) throw new Error(`modules.txt names modules with no android/bridge/<name>/catalog.json: ${unknown.join(", ")}`);
  return ["core", ...new Set(listed.filter((m) => m !== "core"))];
}

/** Every module directory under android/bridge/, listed or not (their Kotlin catalogs are always generated). */
export function allModuleDirs(): string[] {
  return readdirSync(bridgeDir, { withFileTypes: true })
    .filter((d) => d.isDirectory() && existsSync(join(bridgeDir, d.name, "catalog.json")))
    .map((d) => d.name)
    .sort();
}

/**
 * Checks one availability entry: an object of known platform names to booleans. A module under android/bridge/ is an
 * Android implementation, so `android` must be true there (other platforms are filled in when a host exists).
 */
export function platformProblem(what: string, p: unknown): string | null {
  if (!p || typeof p !== "object" || Array.isArray(p)) return `${what}: "platforms" must be an object like {"android": true}`;
  for (const [k, v] of Object.entries(p)) {
    if (!(PLATFORMS as readonly string[]).includes(k)) return `${what}: unknown platform "${k}" (known: ${PLATFORMS.join(", ")})`;
    if (typeof v !== "boolean") return `${what}: platforms.${k} must be true or false`;
  }
  if ((p as Platforms).android !== true) return `${what}: platforms.android must be true (android/bridge modules are the Android host)`;
  return null;
}

export function readFragment(name: string): Catalog {
  const f = JSON.parse(readFileSync(join(bridgeDir, name, "catalog.json"), "utf8"));
  const methods: Record<string, MethodShape> = f.methods ?? {};
  for (const [m, s] of Object.entries(methods)) {
    const bad = platformProblem(`${name}: method ${m}`, s.platforms);
    if (bad) throw new Error(bad);
  }
  const events: Record<string, Record<string, string>> = {};
  const eventPlatforms: Record<string, Platforms> = {};
  for (const [e, entry] of Object.entries<{ payload?: Record<string, string>; platforms?: Platforms }>(f.events ?? {})) {
    if (!entry || typeof entry.payload !== "object") throw new Error(`${name}: event ${e} must be {"payload": {...}, "platforms": {...}}`);
    const bad = platformProblem(`${name}: event ${e}`, entry.platforms);
    if (bad) throw new Error(bad);
    events[e] = entry.payload;
    eventPlatforms[e] = entry.platforms!;
  }
  return { minWebView: f.minWebView, capabilities: f.capabilities ?? {}, methods, events, eventPlatforms };
}

/** Merges module fragments (in the given order): capabilities, methods and events must not repeat, except an identical event. */
export function mergeFragments(frags: [string, Catalog][]): Catalog {
  const out: Catalog = { capabilities: {}, methods: {}, events: {}, eventPlatforms: {}, docs: {} };
  for (const [name, f] of frags) {
    if (f.minWebView !== undefined) out.minWebView = Math.max(out.minWebView ?? 0, f.minWebView);
    for (const [id, cap] of Object.entries(f.capabilities)) {
      if (out.capabilities[id]) throw new Error(`capability ${id} is in two modules (${name})`);
      const { doc, ...rest } = cap;
      if (!doc) throw new Error(`${name}: capability ${id} has no "doc" (the doc file its prose goes to)`);
      out.capabilities[id] = rest;
      out.docs![id] = doc;
    }
    for (const [m, shape] of Object.entries(f.methods)) {
      if (out.methods[m]) throw new Error(`method ${m} is in two modules (${name})`);
      out.methods[m] = shape;
    }
    for (const [e, shape] of Object.entries(f.events)) {
      if (out.events[e] && JSON.stringify(out.events[e]) !== JSON.stringify(shape)) throw new Error(`event ${e} has two different shapes (${name})`);
      out.events[e] = shape;
      const p = f.eventPlatforms?.[e] ?? { android: true };
      if (out.eventPlatforms![e] && JSON.stringify(out.eventPlatforms![e]) !== JSON.stringify(p)) throw new Error(`event ${e} has two different platforms (${name})`);
      out.eventPlatforms![e] = p;
    }
  }
  return out;
}

/** The merged catalog of a module list. Modules merge in name order (core first), whatever the list order. */
export function mergedCatalog(names = moduleNames()): Catalog {
  const sorted = [...names].sort((a, b) => (a === "core" ? -1 : b === "core" ? 1 : a.localeCompare(b)));
  return mergeFragments(sorted.map((n) => [n, readFragment(n)]));
}

/** The catalog the build ships (sample apps are checked against it). */
export const source: Catalog = mergedCatalog();
export const catalog = source;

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
${section(Object.fromEntries(Object.entries(cat.events).map(([e, payload]) => [e, { payload, platforms: cat.eventPlatforms?.[e] ?? { android: true } }])))}
  }
}
`;
}

/** The doc files; each capability names its file in `doc` (catalog.json of its module). */
export const GROUPS: { file: string; what: string }[] = [
  { file: "people", what: "contacts, SMS, calls, call log" },
  { file: "storage", what: "phone files, photos, video, audio" },
  { file: "calendar-alerts", what: "calendar, reminders, notifications, tiles, widgets" },
  { file: "intents", what: "open links, start other apps, receive shares" },
  { file: "device", what: "sensors, camera, mic, screen, torch, volume, speech, keystore, clipboard" },
  { file: "connectivity", what: "NFC, USB, Bluetooth, Wi-Fi, local network, internet" },
  { file: "system", what: "installed apps, usage stats, accounts, sign-in, passkeys, push" },
  { file: "special", what: "notification listener, accessibility, default roles, device admin, call screening" },
  { file: "background", what: "background runs, keep running, media controls, GPS in the background, geofences, wallpaper, keyboard" },
  { file: "basics", what: "errors, events, raw bridge, web APIs that are not bridge calls" },
];

/** The doc files with the capabilities of [cat] that go to each (a file with none is left out of the index). */
export function groupsFor(cat: Catalog): { file: string; what: string; caps: string[] }[] {
  return GROUPS.map((g) => ({ ...g, caps: Object.keys(cat.capabilities).filter((c) => cat.docs?.[c] === g.file) }));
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
  const head = `- \`${id}\` (${c.risk}): ${c.summary}.`;
  if (!c.methods.length && !c.events.length) return `${head} No bridge method.`;
  return [head, ...shapeLines(c, cat)].join("\n");
}

function netFetchLine(cat: Catalog): string {
  const s = cat.methods["net.fetch"];
  const ret = s.returns === "null" ? "" : ` → \`${s.returns}\``;
  return `- \`net.fetch\` (no capability): HTTPS reads of any public URL, no CORS limits, no cookies.\n  - \`net.fetch\` \`${fieldsText(s.args)}\`${ret}`;
}

export function groupBlock(caps: string[], cat: Catalog = catalog): string {
  return [
    "Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.",
    "",
    ...caps.map((id) => methodsLine(id, cat)),
    // net.fetch belongs to no capability, so it is listed with the network capabilities it sits next to.
    ...(caps.includes("net.local") && cat.methods["net.fetch"] ? [netFetchLine(cat)] : []),
  ].join("\n");
}

export function indexDoc(cat: Catalog = catalog): string {
  const groups = groupsFor(cat);
  const rows = groups.filter((g) => g.file !== "basics" && g.caps.length)
    .map((g) => `- \`js-bridge/${g.file}\` (${g.what}): ${g.caps.map((c) => `\`${c}\``).join(" ")}`)
    .join("\n");
  const noMethod = groups.find((g) => g.file === "basics")!.caps.map((c) => `\`${c}\``).join(" ");
  return `# Barebone JS bridge: index

GENERATED by scripts/build-bridge-docs.ts from the bridge modules (android/bridge/) of the build. Do not edit.
Any question about what the phone can do (features, sensors, data) or any phone call from app code: read this index first, never answer from memory. Find the capability below, then read ONLY that one file: \`skill.read name=js-bridge/<file>\` (exact path, no .md). Errors, events and \`has()\`: \`skill.read name=js-bridge/basics\`.

\`\`\`js
import { ready, call, on, has } from '/_barebone/v1/bridge.js';
await ready();
const rows = await call('contacts.list', { limit: 50 });
\`\`\`

## Manifest

Declare each capability the app calls, with a plain-language \`reason\` of 10-140 characters (apps.verify fails otherwise). Ids only from this index. Tracking steps and light:

\`\`\`json
"capabilities": [ { "id": "sensors", "reason": "Show your step count and the light level" } ]
\`\`\`

No phone features: \`"capabilities": []\`. Manifest-only ids with no methods: ${noMethod}.

\`net.fetch\` (HTTPS reads of a feed or API, no CORS limits, no cookies) needs no capability and reaches any public https URL. Plain \`fetch()\` to any https origin works too.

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

/** "tiles" -> "Tiles", "roles-browser" -> "RolesBrowser", "a11y" -> "A11y". */
export function camel(name: string): string {
  return name.split("-").map((p) => p[0].toUpperCase() + p.slice(1)).join("");
}

/**
 * android/bridge/<name>/src/main/java/app/barebone/bridge/gen/<Name>Catalog.kt: one module's catalog as Kotlin, for its provider
 * (BridgeModuleProvider.catalog). Capability -> its methods and events; each method's argument names (in catalog
 * order), the ones it requires, and the top-level fields of its result when that is one object or a list of objects
 * (null otherwise); each event's payload fields.
 */
export function moduleKotlin(name: string, cat: Catalog): string {
  const caps = Object.entries(cat.capabilities).map(
    ([id, c]) => `            ${kq(id)} to ModuleCatalog.Cap(listOf(${c.methods.map(kq).join(", ")}), listOf(${c.events.map(kq).join(", ")})),`,
  );
  const methods = Object.entries(cat.methods).map(([m, s]) => {
    const args = Object.keys(s.args).join(" ");
    const required = Object.entries(s.args).filter(([, v]) => !optional(v)).map(([k]) => k).join(" ");
    const r = resultFields(s.returns);
    const result = r ? `${kq(r.fields.join(" "))}, ${r.list}` : "null";
    return `            ${kq(m)} to ModuleCatalog.method(${kq(args)}, ${kq(required)}, ${result}),`;
  });
  const events = Object.entries(cat.events).map(([e, f]) => `            ${kq(e)} to ModuleCatalog.fields(${kq(Object.keys(f).join(" "))}),`);
  const block = (lines: string[]) => (lines.length ? `\n${lines.join("\n")}\n        ` : "");
  return `// GENERATED by scripts/build-bridge-docs.ts from android/bridge/${name}/catalog.json. Do not edit.
package app.barebone.bridge.gen

import app.barebone.bridge.ModuleCatalog

/** The catalog of the ${name} bridge module. */
object ${camel(name).replace(/^(\d)/, "_$1")}Catalog {
    val catalog = ModuleCatalog(
        capabilities = mapOf(${block(caps)}),
        methods = mapOf(${block(methods)}),
        events = mapOf(${block(events)}),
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

/** The bullets of one module for doc file [doc], from android/bridge/<module>/js-bridge/<module>.md (sections `<!-- doc: x -->`). */
export function proseOf(module: string, doc: string, dir = bridgeDir): string[] {
  const file = join(dir, module, "js-bridge", `${module}.md`);
  if (!existsSync(file)) return [];
  const bullets: string[] = [];
  let at = "";
  for (const line of readFileSync(file, "utf8").split("\n")) {
    const m = line.match(/^<!-- doc: ([\w-]+) -->$/);
    if (m) at = m[1];
    else if (at === doc && line.startsWith("- ")) bullets.push(line);
    else if (at === doc && bullets.length && line.trim()) bullets[bullets.length - 1] += `\n${line}`;
  }
  return bullets;
}

/** The head of a doc file with the bullets of the modules in [names] where its `<!-- prose: a b -->` marker is. */
export function assembleDoc(head: string, doc: string, names: string[]): string {
  const m = head.match(/^<!-- prose:([^>]*)-->$/m);
  if (!m) throw new Error(`js-bridge/${doc}.md: no <!-- prose: ... --> marker`);
  const first = m[1].trim().split(/\s+/).filter(Boolean);
  const present = new Set(names);
  const order = [...first.filter((n) => present.has(n)), ...names.filter((n) => !first.includes(n)).sort()];
  const bullets = order.flatMap((n) => proseOf(n, doc));
  return head.replace(m[0], bullets.join("\n"));
}

/** Every generated file, and the problems found while making them. */
export function outputs(names = moduleNames()): { files: Record<string, string>; problems: string[] } {
  const cat = mergedCatalog(names);
  const known = new Set(GROUPS.map((g) => g.file));
  for (const [id, doc] of Object.entries(cat.docs ?? {})) if (!known.has(doc)) throw new Error(`capability ${id}: "doc" ${doc} is not a doc file`);
  const listed = new Set(Object.values(cat.capabilities).flatMap((c) => c.methods));
  const listedEvents = new Set(Object.values(cat.capabilities).flatMap((c) => c.events));
  const problems: string[] = [];
  // net.fetch needs no capability (any app may fetch any public https URL), so no capability lists it.
  for (const m of Object.keys(cat.methods)) if (!listed.has(m) && m !== "net.fetch") problems.push(`methods.${m}: no capability lists it`);
  for (const e of Object.keys(cat.events)) if (!listedEvents.has(e)) problems.push(`events.${e}: no capability lists it`);
  for (const c of Object.values(cat.capabilities)) {
    for (const m of c.methods) if (!cat.methods[m]) throw new Error(`method ${m} has no shape in its module's catalog.json`);
    for (const e of c.events) if (!cat.events[e]) throw new Error(`event ${e} has no shape in its module's catalog.json`);
  }
  const out = join(root, "android/app/src/main");
  const skills = join(out, "assets/agent/skills");
  const files: Record<string, string> = {
    [join(out, "assets/agent/bridge-catalog.json")]: catalogJson(cat),
    [join(skills, "js-bridge.md")]: indexDoc(cat),
  };
  // Each module's catalog as Kotlin, whether or not the build lists the module (a later build may).
  for (const name of allModuleDirs()) {
    files[join(bridgeDir, name, "src/main/java/app/barebone/bridge/gen", `${camel(name)}Catalog.kt`)] = moduleKotlin(name, readFragment(name));
  }
  for (const f of readdirSync(docHeadDir).filter((f) => f.endsWith(".md"))) {
    if (!GROUPS.some((g) => `${g.file}.md` === f)) throw new Error(`js-bridge/${f}: not a doc file in GROUPS`);
  }
  for (const g of groupsFor(cat)) {
    const headFile = join(docHeadDir, `${g.file}.md`);
    if (!existsSync(headFile)) throw new Error(`${headFile}: missing`);
    const path = join(skills, "js-bridge", `${g.file}.md`);
    const marker = "<!-- GENERATED by scripts/build-bridge-docs.ts. Do not edit. -->\n";
    if (g.file === "basics") {
      files[path] = marker + readFileSync(headFile, "utf8");
      continue;
    }
    if (!g.caps.length) continue;
    const text = marker + assembleDoc(readFileSync(headFile, "utf8"), g.file, names);
    const next = groupDoc(g.file, text, g.caps, cat);
    if (next === null) throw new Error(`${headFile}: missing generated markers`);
    files[path] = next;
    for (const p of proseMismatches(next, g.caps, cat)) problems.push(`js-bridge/${g.file}.md: ${p}`);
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
