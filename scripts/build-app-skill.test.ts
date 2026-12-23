// Tests for scripts/build-app-skill.ts: builds the barebone-app skill into a temp folder (never the repo) and checks
// its files, its links, the llms.txt it is announced by, and the two node scripts. The scripts run under
// `node` where it is installed and under Bun elsewhere; that they import only node built-ins is checked either way.
import { beforeAll, describe, expect, test } from "bun:test";
import { cpSync, mkdirSync, mkdtempSync, existsSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, posix, resolve } from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { buildAppSkill } from "./build-app-skill.ts";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const node = Bun.which("node");
const runner = node ?? process.execPath;
let out = "";
let temp = "";

function walk(dir: string, prefix = ""): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const rel = prefix ? `${prefix}/${e.name}` : e.name;
    return e.isDirectory() ? walk(join(dir, e.name), rel) : [rel];
  });
}

const mdFiles = () => walk(out).filter((f) => f.endsWith(".md"));

beforeAll(async () => {
  temp = mkdtempSync(join(tmpdir(), "barebone-app-skill-"));
  out = join(temp, "barebone-app");
  await buildAppSkill(out);
});

describe("the skill folder", () => {
  test("SKILL.md has frontmatter with name and description", () => {
    const text = readFileSync(join(out, "SKILL.md"), "utf8");
    const fm = text.match(/^---\n([\s\S]*?)\n---\n/);
    expect(fm).not.toBeNull();
    expect(fm![1]).toMatch(/^name: barebone-app$/m);
    expect(fm![1]).toMatch(/^description: .+/m);
  });

  test("exactly one SKILL.md", () => {
    expect(walk(out).filter((f) => f.split("/").pop() === "SKILL.md")).toEqual(["SKILL.md"]);
  });

  test("no phone or repo command is left in any Markdown file", () => {
    const forbidden = [/skill\.read/, /docs_read/, /scripts\/web-runtime\.ts/, /tools\/barebone-lint\/cli\.js/, /app_(write|edit|verify)\b/];
    for (const file of mdFiles()) {
      const text = readFileSync(join(out, file), "utf8");
      for (const re of forbidden) expect({ file, hit: re.test(text) }).toEqual({ file, hit: false });
    }
  });

  test("every relative Markdown link resolves to a file in the skill", () => {
    for (const file of mdFiles()) {
      const text = readFileSync(join(out, file), "utf8");
      for (const [, target] of text.matchAll(/\]\(([^)\s]+)\)/g)) {
        if (/^[a-z]+:/i.test(target) || target.startsWith("#")) continue;
        const path = target.split("#")[0];
        expect({ file, target, exists: existsSync(join(out, posix.dirname(file), path)) }).toEqual({ file, target, exists: true });
      }
    }
  });

  test("every references/ path mentioned in SKILL.md exists", () => {
    const text = readFileSync(join(out, "SKILL.md"), "utf8");
    const paths = [...text.matchAll(/references\/[A-Za-z0-9_./-]+/g)].map((m) => m[0].replace(/[./]+$/, "") + (m[0].endsWith("/") ? "/" : ""));
    expect(paths.length).toBeGreaterThan(5);
    for (const p of paths) {
      const full = join(out, p);
      const ok = p.endsWith("/") ? statSync(full, { throwIfNoEntry: false })?.isDirectory() : existsSync(full);
      expect({ p, ok }).toEqual({ p, ok: true });
    }
  });

  test("the bridge catalog and the runtime are in the skill", () => {
    expect(existsSync(join(out, "references/bridge-catalog.json"))).toBe(true);
    expect(existsSync(join(out, "runtime/v1/bridge.js"))).toBe(true);
    expect(existsSync(join(out, "runtime/v1/theme.css"))).toBe(true);
  });

  test("the node scripts import only node built-ins", () => {
    for (const script of ["scripts/add-runtime.mjs", "scripts/lint.mjs"]) {
      const text = readFileSync(join(out, script), "utf8");
      const specs = [...text.matchAll(/(?:from|import)\s*"((?:node:)?[\w./:@-]+)"/g)].map((m) => m[1]);
      expect(specs.length).toBeGreaterThan(0);
      for (const spec of specs) expect({ script, spec, builtin: spec.startsWith("node:") }).toEqual({ script, spec, builtin: true });
      expect(text).not.toMatch(/\bBun\./);
    }
  });
});

describe("llms.txt", () => {
  test("every barebone.dev/skill/ URL maps to a file of the skill", () => {
    const llms = readFileSync(join(root, "web/static/llms.txt"), "utf8");
    const urls = [...llms.matchAll(/https:\/\/barebone\.dev\/skill\/[^\s)]+/g)].map((m) => m[0]);
    expect(urls.length).toBeGreaterThan(2);
    for (const url of urls) {
      if (url.endsWith(".tar.gz")) {
        // The tarball is written by the CLI beside the folder (scripts/build-app-skill.ts), not by buildAppSkill.
        expect(url).toBe("https://barebone.dev/skill/barebone-app.tar.gz");
        expect(readFileSync(join(root, "scripts/build-app-skill.ts"), "utf8")).toContain('"barebone-app.tar.gz"');
        continue;
      }
      const rel = url.replace("https://barebone.dev/skill/barebone-app/", "");
      expect({ url, exists: existsSync(join(out, rel)) }).toEqual({ url, exists: true });
    }
  });
});

describe("the node scripts", () => {
  test("add-runtime.mjs copies the runtime into a site, and lint passes on samples/files", () => {
    const site = join(temp, "files-site");
    cpSync(join(root, "samples/files"), site, { recursive: true });
    const add = spawnSync(runner, [join(out, "scripts/add-runtime.mjs"), site], { encoding: "utf8" });
    expect(add.status).toBe(0);
    expect(existsSync(join(site, "_barebone/v1/bridge.js"))).toBe(true);
    expect(existsSync(join(site, "_barebone/v1/theme.css"))).toBe(true);
    const lint = spawnSync(runner, [join(out, "scripts/lint.mjs"), site], { encoding: "utf8" });
    expect(lint.stdout + lint.stderr).toContain("errors");
    expect(lint.status).toBe(0);
  });

  test("add-runtime.mjs exits 1 when the folder is missing", () => {
    const r = spawnSync(runner, [join(out, "scripts/add-runtime.mjs"), join(temp, "no-such-folder")], { encoding: "utf8" });
    expect(r.status).toBe(1);
  });

  test("lint.mjs exits 1 when the manifest declares a made-up capability (the catalog is found)", () => {
    const site = join(temp, "bad-site");
    cpSync(join(root, "samples/files"), site, { recursive: true });
    const manifestPath = join(site, "manifest.json");
    const manifest = JSON.parse(readFileSync(manifestPath, "utf8"));
    manifest.barebone = { capabilities: [{ id: "made.up.capability", reason: "This capability does not exist anywhere" }] };
    writeFileSync(manifestPath, JSON.stringify(manifest, null, 2));
    const r = spawnSync(runner, [join(out, "scripts/lint.mjs"), site], { encoding: "utf8" });
    expect(r.status).toBe(1);
    expect(r.stdout).toMatch(/error/);
  });
});

describe("the skill's content", () => {
  const catalog = JSON.parse(readFileSync(join(root, "android/app/src/main/assets/agent/bridge-catalog.json"), "utf8")) as {
    capabilities: Record<string, unknown>;
    methods: Record<string, unknown>;
    events: Record<string, unknown>;
  };
  // The skill's own content: SKILL.md and the references (not the runtime copy, which is shipped code).
  const texts = () => walk(out).filter((f) => f === "SKILL.md" || (f.startsWith("references/") && /\.(md|html|js)$/.test(f))).map((f) => ({ f, text: readFileSync(join(out, f), "utf8") }));

  test("every call, invoke, on or subscribe names a real method or event", () => {
    const known = new Set([...Object.keys(catalog.methods), ...Object.keys(catalog.events)]);
    for (const { f, text } of texts()) {
      for (const [, name] of text.matchAll(/\b(?:call|invoke|on|subscribe)\(\s*'([a-z][\w]*\.[\w.]+)'/g)) {
        expect({ f, name, known: known.has(name) }).toEqual({ f, name, known: true });
      }
    }
  });

  test("every has('...') is a method prefix, except where the text says it is always false", () => {
    const methods = Object.keys(catalog.methods);
    for (const { f, text } of texts()) {
      for (const line of text.split("\n")) {
        if (line.includes("always false")) continue;
        for (const [, prefix] of line.matchAll(/\bhas\('([^']+)'\)/g)) {
          const ok = methods.some((m) => m === prefix || m.startsWith(`${prefix}.`));
          expect({ f, prefix, ok }).toEqual({ f, prefix, ok: true });
        }
      }
    }
  });

  test("every catalog capability is named in js-bridge.md", () => {
    const bridge = readFileSync(join(out, "references/js-bridge.md"), "utf8");
    for (const cap of Object.keys(catalog.capabilities)) {
      expect({ cap, named: bridge.includes(`\`${cap}\``) }).toEqual({ cap, named: true });
    }
  });

  test("no on-phone manifest in the recipes", () => {
    for (const f of walk(out).filter((p) => p.includes("recipes/") && p.endsWith(".md"))) {
      expect({ f, hit: /"barebone": 1/.test(readFileSync(join(out, f), "utf8")) }).toEqual({ f, hit: false });
    }
  });

  test("no harness, app_verify or sandbox wording", () => {
    for (const { f, text } of texts().filter((t) => t.f.endsWith(".md"))) {
      for (const word of ["harness", "app_verify", "sandbox"]) {
        expect({ f, word, hit: text.includes(word) }).toEqual({ f, word, hit: false });
      }
    }
  });

  test("SKILL.md is at most 90 lines", () => {
    expect(readFileSync(join(out, "SKILL.md"), "utf8").split("\n").length).toBeLessThanOrEqual(90);
  });

  test("a website built from SKILL.md's manifest and the list-detail template lints with 0 errors", () => {
    const skillMd = readFileSync(join(out, "SKILL.md"), "utf8");
    const block = [...skillMd.matchAll(/```json\n([\s\S]*?)```/g)].map((m) => m[1]).find((b) => b.includes('"barebone"'));
    expect(block).toBeDefined();
    const site = join(temp, "example-site");
    mkdirSync(site, { recursive: true });
    writeFileSync(join(site, "manifest.json"), block!);
    let html = readFileSync(join(out, "references/barebone-design/templates/list-detail.html"), "utf8");
    if (!/rel="manifest"/.test(html)) html = html.replace("<head>", '<head>\n  <link rel="manifest" href="manifest.json" />');
    writeFileSync(join(site, "index.html"), html);
    const add = spawnSync(runner, [join(out, "scripts/add-runtime.mjs"), site], { encoding: "utf8" });
    expect(add.status).toBe(0);
    const lint = spawnSync(runner, [join(out, "scripts/lint.mjs"), site], { encoding: "utf8" });
    expect(lint.stdout).toMatch(/^0 errors,/m);
    expect(lint.status).toBe(0);
  });
});
