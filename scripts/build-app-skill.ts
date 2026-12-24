#!/usr/bin/env bun
// Builds the self-contained `barebone-app` Agent Skill: the folder a coding agent (Claude Code, Codex, Cursor...)
// reads to build Barebone websites in a project that does not contain this repo. Nothing here is committed; the web
// build runs it (web/package.json) and writes web/static/skill/barebone-app/ and barebone-app.tar.gz, which barebone.dev
// serves. The hand-written parts are skill/barebone-app/ (SKILL.md, scripts/add-runtime.mjs); the rest is copied from the
// docs and the generated agent docs (android/app/src/main/assets/agent/skills), with the rules that only make sense on
// the phone or in this repo rewritten here. The sources stay as they are, because the on-phone Agent reads them too.
//
// Every rewrite below is asserted: if a source changes so that a rule no longer matches, the build fails rather than
// shipping the old wording.
//
//   bun scripts/build-app-skill.ts      writes web/static/skill/barebone-app/ and web/static/skill/barebone-app.tar.gz
import { copyFileSync, cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { dirname, join, posix, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { writeWebRuntime } from "./web-runtime.ts";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const skillSrc = join(root, "skill/barebone-app");
const agentSkills = join(root, "android/app/src/main/assets/agent/skills");
const writingAppsSrc = join(root, "docs/writing-apps.md");
const catalogSrc = join(root, "android/app/src/main/assets/agent/bridge-catalog.json");
const lintSrc = join(root, "tools/barebone-lint/cli.js");
const REPO_URL = "https://github.com/acsermely/barebone";

const BARE_DESIGN_SKILL = "barebone-design/SKILL.md";
const BARE_DESIGN_INDEX = "barebone-design/index.md";

function walk(dir: string, prefix = ""): string[] {
  const out: string[] = [];
  for (const e of readdirSync(dir, { withFileTypes: true }).sort((a, b) => (a.name < b.name ? -1 : 1))) {
    const rel = prefix ? `${prefix}/${e.name}` : e.name;
    if (e.isDirectory()) out.push(...walk(join(dir, e.name), rel));
    else out.push(rel);
  }
  return out;
}

/** The agent docs as references/ paths: barebone-design/SKILL.md becomes barebone-design/index.md (see stripFrontmatter). */
function outputPathOf(srcRel: string): string {
  return srcRel === BARE_DESIGN_SKILL ? BARE_DESIGN_INDEX : srcRel;
}

function stripFrontmatter(text: string): string {
  return text.replace(/^---\n[\s\S]*?\n---\n+/, "");
}

/** Rewrites for one source file, keyed by its path in the repo (agent docs: relative to agent/skills/). Each must match. */
const RULES: { file: string; re: RegExp; to: string }[] = [
  { file: "barebone-design/SKILL.md", re: /^- Device: `docs_read path=barebone-design\/references\/<file>`\. Claude Code: `\.claude\/skills\/barebone-design\/references\/<file>`\.\n/m, to: "" },
  { file: "barebone-design/SKILL.md", re: /^# barebone-design\n/m, to: "# Barebone design system\n\nEvery path in this file is relative to `barebone-design/`, this folder in the skill: `references/structure.md` means `barebone-design/references/structure.md`, and `templates/list-detail.html` means `barebone-design/templates/list-detail.html`. Other docs in the skill are relative to `references/`.\n" },
  { file: "barebone-design/SKILL.md", re: /^1\. `app_write`\/`app_edit` print the lint errors of that file; `app_verify` lints the whole app, lists its warnings and loads it\. Zero errors\. External: /m, to: "1. Lint the whole app and fix every error: " },
  { file: "barebone-design/SKILL.md", re: /^2\. `app_verify` also clicks up to 12 visible controls[\s\S]*?Green does not mean every flow works\./m, to: "2. Click through every control in a browser, and read the JS: each `id`, `data-action` and class must be bound. A page that loads without errors does not mean every flow works." },
  { file: "barebone-design/SKILL.md", re: /^4\. Claude Code only: [^\n]*$/m, to: "4. Check the appearance in light and dark." },
  { file: "barebone-design/references/lint.md", re: /^- Device: `app_write` \/ `app_edit` print the lint errors for that file\. `app_verify` lints everything, lists the warnings and fails on errors\.\n/m, to: "" },
  { file: "barebone-design/references/recipes/offline.md", re: /`app_verify` and Preview do not show whether a worker works\./, to: "A lint run or a browser preview does not show whether a worker works." },
  { file: "barebone-design/references/recipes/offline.md", re: /\*\*A hosted website\*\* \(everything in `samples\/`, any published app\): always\./, to: "**A hosted website**: always." },
  { file: "barebone-design/references/recipes/widgets.md", re: /Call `app_verify`\. In its sandbox/, to: "In the on-phone Agent's sandbox" },
  { file: "runtime.md", re: /^## test\.js \(unit tests, run by `app_verify`\)$/m, to: "## test.js (unit tests)" },
  { file: "runtime.md", re: /Import `bridge\.js` only from a my-app\./, to: "Import `bridge.js` from any page that calls the bridge." },
  { file: "js-bridge.md", re: /^GENERATED by scripts\/build-bridge-docs\.ts from the bridge modules \(android\/bridge\/\) of the build\. Do not edit\.$/m, to: "Generated from the bridge modules of the Barebone build. Do not edit." },
  { file: "js-bridge.md", re: /`docs_read path=js-bridge\/<file>` \(exact path, no \.md\)/, to: "`js-bridge/<file>.md`" },
  { file: "js-bridge.md", re: /`docs_read path=js-bridge\/basics`/, to: "`js-bridge/basics.md`" },
  { file: "cdn.md", re: /^# CDN libraries \(my-apps only\)$/m, to: "# CDN libraries" },
  { file: "runtime.md", re: /My-apps may import libraries/, to: "Apps may import libraries" },
  { file: "docs/writing-apps.md", re: /`skill\/barebone-design\/references\/recipes\/offline\.md`/, to: "`barebone-design/references/recipes/offline.md`" },
  { file: "docs/writing-apps.md", re: /\[skill\/barebone-design\/SKILL\.md\]/, to: "[barebone-design/index.md]" },
  // Part 2: the skill is for websites. Each rule below takes out or rewrites on-phone material (asserted, like the rest).
  { file: "barebone-design/references/recipes/bridge.md", re: /```json\n\{\n  "barebone": 1,[\s\S]*?\n```/, to: '```json\n{\n  "name": "Screen Time",\n  "short_name": "Screen Time",\n  "start_url": "./index.html",\n  "scope": "./",\n  "display": "standalone",\n  "icons": [{ "src": "icon.png", "sizes": "512x512", "type": "image/png" }],\n  "barebone": {\n    "capabilities": [{ "id": "sensors", "reason": "Count the steps you walk today" }]\n  }\n}\n```' },
  { file: "barebone-design/references/recipes/bridge.md", re: /`capabilities` lists only what the app calls, each with a plain-language `reason` the user reads on the consent screen\. Ids come from `docs_read path=js-bridge`; never invent one\. A restyle never changes the manifest\./, to: "`barebone.capabilities` lists only what the site calls, each with a plain-language `reason` the user reads on the install sheet. Ids come from the bridge index (`js-bridge.md`); never invent one. A restyle never changes the manifest." },
  { file: "barebone-design/references/recipes/bridge.md", re: /\n## Wallpaper pages[\s\S]*$/, to: "\n" },
  { file: "barebone-design/references/recipes/widgets.md", re: /```json\n\{ "barebone": 1,[\s\S]*?\n```/, to: '```json\n{\n  "name": "<Name>",\n  "short_name": "<Name>",\n  "start_url": "./index.html",\n  "scope": "./",\n  "display": "standalone",\n  "icons": [{ "src": "icon.png", "sizes": "512x512", "type": "image/png" }],\n  "barebone": {\n    "capabilities": [{ "id": "widgets", "reason": "Shows the latest value on the home screen" }]\n  }\n}\n```' },
  { file: "barebone-design/references/recipes/widgets.md", re: /You cannot open web addresses yourself: ask the user for a pasted sample of the answer when you do not know its shape for certain, and say so when you are guessing\./, to: "If you do not know the feed's shape for certain, ask the user for a pasted sample of the answer, and say so when you are guessing." },
  { file: "barebone-design/references/recipes/widgets.md", re: /## 11\. Create and verify\n[\s\S]*?(?=\*\*Cost\.\*\*)/, to: "## 11. Create and verify\n\n1. **Write the files:** `manifest.json` (with its `barebone` member), `index.html`, `main.js`, and `app.css` if you use it. Host them as `references/writing-apps.md` describes.\n2. **Check it.** Run `node <skill>/scripts/lint.mjs <folder>` and fix every error and warning. A plain browser has no bridge, so `widgets.update` cannot run there: keep the code that turns the answer into a card in its own function, and cover it with a unit test (`test.js`, in a `*.test.js` file).\n3. The user opens the installed site once to allow its capabilities; the card appears then. Tell them so.\n\n" },
  { file: "barebone-design/references/recipes/widgets.md", re: /A periodic background run \(`background` with a `periodic` trigger, capability `background`\) fetches and calls `widgets\.update`\. Read `docs_read path=js-bridge\/background` first\./, to: "A periodic background run fetches and calls `widgets.update`. The site declares the `background` capability, a `periodic` trigger and a `background.page` in its `barebone` member (see `references/writing-apps.md`)." },
  { file: "barebone-design/references/recipes/widgets.md", re: /The app shows the same value on its own `index\.html`, a real screen, not a blank page\. A new app starts with an `index\.html`; build on it\./, to: "The site's own `index.html` shows the same value, so its page is never blank." },
  { file: "barebone-design/references/recipes/web.md", re: /\n## Sharing the app\n[\s\S]*$/, to: `

## Sharing the app

To publish the app as a website:

1. Give the folder a web app manifest: \`name\`, \`start_url\`, \`display: "standalone"\`, icons, and a \`barebone\` member that lists the capabilities with their reasons (\`"barebone": { "capabilities": [ { "id": "sensors", "reason": "..." } ] }\`). Link it from every page with \`<link rel="manifest" href="manifest.json">\`.
2. Add the runtime: \`node <skill>/scripts/add-runtime.mjs <folder>\` copies the \`/_barebone/v1/\` runtime the pages import (\`bun\` works too).
3. Host the folder at the root of its own https origin, such as \`https://notes.example.com/\`. Any static host works.
4. Send the site address, or \`https://barebone.dev/i#src=https%3A%2F%2Fnotes.example.com%2F\` (the address URL-encoded after \`#src=\`). With Barebone on the phone the link opens the install sheet; without it barebone.dev shows a preview with a Get Barebone button.
` },
  { file: "barebone-design/references/recipes/offline.md", re: /- \*\*An app made with the Agent\*\*[^\n]*\n/, to: "" },
  { file: "barebone-design/references/recipes/offline.md", re: /const SHELL = \['\.\/', '\.\/app\.css', '\.\/main\.js'\];/, to: "const SHELL = ['./', './app.css', './main.js', '/_barebone/v1/base.css', '/_barebone/v1/tokens.css', '/_barebone/v1/components.css', '/_barebone/v1/theme.css', '/_barebone/v1/motion.js', '/_barebone/v1/app.js', '/_barebone/v1/elements.js', '/_barebone/v1/sheet.js'];" },
  { file: "barebone-design/references/recipes/offline.md", re: /- `SHELL`: every file the first screen needs, your own modules and the `\/_barebone\/v1\/` files the page links included\./, to: "- `SHELL`: every file the first screen needs: your own modules, and the `/_barebone/v1/` files the page links (`motion.js` also loads `app.js`, `sheet.js` and `elements.js`, so list them too)." },
  { file: "cdn.md", re: /The app's CSP allows scripts, styles, fonts and images from any https origin, so nothing needs declaring\./, to: "A website uses its own Content-Security-Policy, so a site that sends one must allow the CDN origin in `script-src` (and in `style-src`, `font-src` or `img-src` where it is used)." },
  { file: "cdn.md", re: /inline import maps are blocked by the CSP\./, to: "an inline import map needs a CSP that allows inline scripts (the lint does not flag one)." },
  { file: "cdn.md", re: /Library code runs with this app's permissions\./, to: "Library code runs with the page's permissions, and can call the bridge the page can." },
  { file: "runtime.md", re: /Canvas code imports `\/_barebone\/v1\/index\.js`\./, to: "Import from `/_barebone/v1/index.js`." },
  { file: "docs/writing-apps.md", re: /\n## An app made with the agent\n[\s\S]*?(?=### Working offline)/, to: "\n" },
  { file: "docs/writing-apps.md", re: /\n## Building with a coding agent\n[\s\S]*?(?=## Capabilities)/, to: "\n" },
  { file: "docs/writing-apps.md", re: /`apps\.develop` lets an installed web app[^\n]*\n\n/, to: "" },
  { file: "docs/writing-apps.md", re: /An app made with the agent opens offline anyway, because its files are on the phone; it needs one only for what it loads from elsewhere, such as a CDN library\. /, to: "" },
  { file: "docs/writing-apps.md", re: /The linter runs the same checks the phone runs when the agent applies a change\./, to: "The linter runs the same checks the phone runs on an app." },
  { file: "docs/writing-apps.md", re: /The Agent runs them each time it checks an app, with a stand-in bridge\. ?/, to: "" },
  { file: "docs/writing-apps.md", re: /, and `wasm` lets an app made with the agent run WebAssembly\./, to: "." },
  { file: "docs/writing-apps.md", re: /A Barebone app is a web app\. There are two ways to make one:\n\n- \*\*A website\.\*\* Host it anywhere/, to: "A Barebone app is a web app. Host it anywhere" },
  { file: "docs/writing-apps.md", re: /- \*\*An app made with the agent\.\*\*[^\n]*\n\nBoth use the same bridge, capabilities and grants\.\n\n/, to: "\n" },
  { file: "docs/writing-apps.md", re: /`\/_barebone\/v1\/` is a small library\. The launcher serves it to apps made with the agent; a website ships its own copy/, to: "`/_barebone/v1/` is a small library. A website ships its own copy" },
];

/** Applied to every copied doc; not required to match. */
const EVERY: [RegExp, string][] = [
  [/<!-- GENERATED by scripts\/build-bridge-docs\.ts\. Do not edit\. -->/g, "<!-- Generated from the Barebone bridge modules. Do not edit. -->"],
  [/<!-- GENERATED by tools\/barebone-design [^>]*-->/g, "<!-- Generated from the Barebone design tokens and icons. Do not edit. -->"],
];

/** Repo commands and paths that the reader's own project replaces. */
const COMMANDS: [RegExp, string][] = [
  [/In a Barebone checkout, /g, ""],
  [/bun scripts\/web-runtime\.ts (<[^>]+>)/g, "node <skill>/scripts/add-runtime.mjs $1"],
  [/bun tools\/barebone-lint\/cli\.js/g, "node <skill>/scripts/lint.mjs"],
  [/`scripts\/web-runtime\.ts`/g, "`<skill>/scripts/add-runtime.mjs`"],
  [/`bun scripts\/barebone-link\.ts pull <id> <folder>`/g, `\`barebone-link.ts pull <id> <folder>\` (in the [Barebone repository](${REPO_URL}))`],
];

/** A doc name as the phone's tools wrote it (`skill.read name=X`, `docs_read path=X`) to a path under references/. */
function makeResolver(outputs: Set<string>) {
  return (name: string): string => {
    if (name === BARE_DESIGN_SKILL || name === BARE_DESIGN_INDEX) return BARE_DESIGN_INDEX;
    if (name.endsWith(".md") && outputs.has(name)) return name;
    if (outputs.has(`${name}.md`)) return `${name}.md`;
    if (outputs.has(name)) return name;
    throw new Error(`doc reference "${name}" matches no file in the skill`);
  };
}

/** Markdown links: a link into this repo becomes the path in the skill, or a GitHub link when the skill has no such file. */
function rewriteLinks(text: string, fromRepoDir: string, fromOutDir: string, outputs: Set<string>): string {
  return text.replace(/\]\(([^)\s]+)\)/g, (whole, target: string) => {
    if (/^[a-z]+:/i.test(target) || target.startsWith("#") || target.startsWith("/")) return whole;
    const [pathPart, fragment] = target.split("#", 2);
    if (!pathPart) return whole;
    const repoPath = posix.normalize(posix.join(fromRepoDir, pathPart));
    let skillPath: string | undefined;
    if (repoPath.startsWith("skill/barebone-design/")) {
      const rest = repoPath.slice("skill/barebone-design/".length);
      skillPath = outputPathOf(`barebone-design/${rest}`);
    } else if (repoPath.startsWith("android/app/src/main/assets/agent/skills/")) {
      skillPath = outputPathOf(repoPath.slice("android/app/src/main/assets/agent/skills/".length));
    }
    if (skillPath !== undefined) {
      if (!outputs.has(skillPath)) throw new Error(`link ${target} in ${fromRepoDir} matches no file in the skill`);
      const link = posix.relative(posix.dirname(fromOutDir), skillPath);
      return `](${link}${fragment ? `#${fragment}` : ""})`;
    }
    return `](${REPO_URL}/blob/main/${repoPath}${fragment ? `#${fragment}` : ""})`;
  });
}

function rewriteDoc(text: string, key: string, repoDir: string, outRel: string, outputs: Set<string>): string {
  const resolve = makeResolver(outputs);
  let out = text;
  for (const rule of RULES.filter((r) => r.file === key)) {
    if (!rule.re.test(out)) throw new Error(`rewrite for ${key} did not match: ${rule.re}`);
    out = out.replace(rule.re, rule.to);
  }
  for (const [re, to] of EVERY) out = out.replace(re, to);
  for (const [re, to] of COMMANDS) out = out.replace(re, to);
  out = out.replace(/(?:skill\.read name=|docs_read path=)([A-Za-z0-9_./-]+)/g, (_m, raw: string) => {
    const trailingDot = raw.endsWith(".");
    const name = trailingDot ? raw.slice(0, -1) : raw;
    return resolve(name) + (trailingDot ? "." : "");
  });
  return rewriteLinks(out, repoDir, outRel, outputs);
}

type Catalog = {
  capabilities: Record<string, { methods?: string[]; events?: string[] }>;
  methods: Record<string, { platforms?: Record<string, boolean> }>;
};

/**
 * The "## Platforms" section of js-bridge.md, from the catalog: which capabilities each platform has. A capability is
 * there on a platform when its methods are (an event with no platforms list of its own follows its capability).
 */
export function platformsSection(catalog: Catalog): string {
  const on = (m: string, p: string) => catalog.methods[m]?.platforms?.[p] === true;
  const ids = (xs: string[]) => xs.map((x) => `\`${x}\``).join(", ");
  const all: string[] = [], androidOnly: string[] = [], partial: string[] = [], byName: string[] = [], noMethods: string[] = [];
  for (const [id, cap] of Object.entries(catalog.capabilities)) {
    const methods = cap.methods ?? [];
    if (methods.length === 0) {
      (id.startsWith("android.") ? byName : noMethods).push(id);
      continue;
    }
    const missingMac = methods.filter((m) => !on(m, "macos"));
    const missingLinux = methods.filter((m) => !on(m, "linux"));
    const missingAndroid = methods.filter((m) => !on(m, "android"));
    if (!missingMac.length && !missingLinux.length && !missingAndroid.length) all.push(id);
    else if (missingMac.length === methods.length && missingLinux.length === methods.length) androidOnly.push(id);
    else {
      const parts: string[] = [];
      const same = missingMac.join() === missingLinux.join();
      if (same && missingMac.length) parts.push(`not on macOS or Linux: ${ids(missingMac)}`);
      else {
        if (missingMac.length) parts.push(`not on macOS: ${ids(missingMac)}`);
        if (missingLinux.length) parts.push(`not on Linux: ${ids(missingLinux)}`);
      }
      partial.push(`\`${id}\` (${parts.join("; ")})`);
    }
  }
  return `
## Platforms

Which capabilities each platform has, from the catalog's \`platforms\` lists. Each line is one group; a capability is on a platform when its methods are.

- **On Android, macOS and Linux:** ${ids(all)}.
- **Android only:** ${ids(androidOnly)}.
- **Partly:** ${partial.join("; ")}.
- **Android only by name, no methods:** ${ids(byName)}.
- **No methods, not covered here:** ${ids(noMethods)}. These are browser APIs or manifest-only ids; check the feature's own page in this reference before using one.

An Android-only capability does not stop an install on macOS or Linux: the install accepts any id in the catalog. There the call fails with \`unsupported\`, so check \`supports(id)\` first. \`background\` is Android only, so a site's triggers do not run on macOS or Linux.
`;
}

/** Writes the skill to outDir (cleaned first). */
export async function buildAppSkill(outDir: string): Promise<void> {
  rmSync(outDir, { recursive: true, force: true });
  mkdirSync(outDir, { recursive: true });
  const refs = join(outDir, "references");
  mkdirSync(refs, { recursive: true });

  // The agent docs' paths in the skill, and the set every rewrite checks against.
  const agentFiles = walk(agentSkills);
  const outputs = new Set<string>(["writing-apps.md", "bridge-catalog.json"]);
  for (const rel of agentFiles) outputs.add(outputPathOf(rel));

  copyFileSync(join(skillSrc, "SKILL.md"), join(outDir, "SKILL.md"));
  copyFileSync(join(root, "LICENSE"), join(outDir, "LICENSE"));

  writeFileSync(join(refs, "writing-apps.md"), rewriteDoc(readFileSync(writingAppsSrc, "utf8"), "docs/writing-apps.md", "docs", "writing-apps.md", outputs));

  for (const rel of agentFiles) {
    const dest = join(refs, outputPathOf(rel));
    mkdirSync(dirname(dest), { recursive: true });
    const src = join(agentSkills, rel);
    if (rel === BARE_DESIGN_SKILL) {
      writeFileSync(dest, stripFrontmatter(rewriteDoc(readFileSync(src, "utf8"), rel, `android/app/src/main/assets/agent/skills/${dirname(rel)}`, BARE_DESIGN_INDEX, outputs)));
    } else if (rel.endsWith(".md")) {
      const repoDir = posix.dirname(`android/app/src/main/assets/agent/skills/${rel}`);
      writeFileSync(dest, rewriteDoc(readFileSync(src, "utf8"), rel, repoDir, rel, outputs));
    } else {
      copyFileSync(src, dest);
    }
  }
  copyFileSync(catalogSrc, join(refs, "bridge-catalog.json"));
  const bridgeIndex = join(refs, "js-bridge.md");
  writeFileSync(bridgeIndex, readFileSync(bridgeIndex, "utf8") + platformsSection(JSON.parse(readFileSync(catalogSrc, "utf8")) as Catalog));

  writeWebRuntime(join(outDir, "runtime/v1"));

  mkdirSync(join(outDir, "scripts"), { recursive: true });
  copyFileSync(join(skillSrc, "scripts/add-runtime.mjs"), join(outDir, "scripts/add-runtime.mjs"));

  // The linter, bundled to run under plain node: no node_modules in the skill.
  const built = await Bun.build({ entrypoints: [lintSrc], target: "node", format: "esm", minify: true });
  if (!built.success) throw new Error(`lint bundle failed: ${built.logs.map(String).join("\n")}`);
  const lint = await built.outputs[0].text();
  writeFileSync(join(outDir, "scripts/lint.mjs"), `#!/usr/bin/env node\n${lint}`);
}

// `bun scripts/build-app-skill.ts` writes web/static/skill/barebone-app/ and the tarball beside it.
if (import.meta.main) {
  const skillDir = join(root, "web/static/skill");
  const outDir = join(skillDir, "barebone-app");
  await buildAppSkill(outDir);
  const tarball = join(skillDir, "barebone-app.tar.gz");
  rmSync(tarball, { force: true });
  // Plain tar with a top-level barebone-app/ folder, so `tar xz -C ~/.claude/skills` installs it.
  const tar = spawnSync("tar", ["-czf", tarball, "-C", skillDir, "barebone-app"], { encoding: "utf8" });
  if (tar.status !== 0) throw new Error(`tar failed: ${tar.stderr}`);
  console.log(`wrote ${relative(root, outDir)} and ${relative(root, tarball)}`);
}
