// Builds deft.fyi's hosted apps: every apps/<name>/ with a manifest.json becomes web/static/apps/<name>/,
// signed with secrets/author.key when that exists. The runtime goes to web/static/_deft/v1/ once.
// Run by `bun run build` in web/ before vite build. Both output folders are generated and git-ignored.
import { existsSync, readdirSync, rmSync, statSync } from "node:fs";
import { join } from "node:path";
import { buildSite } from "./deft.ts";
import { writeWebRuntime } from "./web-runtime.ts";

const root = join(import.meta.dir, "..");
const appsDir = join(root, "apps");
const outRoot = join(root, "web/static/apps");
const runtimeOut = join(root, "web/static/_deft/v1");
const keyPath = join(root, "secrets/author.key");

// Start clean so a removed app does not stay published.
rmSync(outRoot, { recursive: true, force: true });
rmSync(join(root, "web/static/_deft"), { recursive: true, force: true });

const key = existsSync(keyPath) ? keyPath : undefined;
if (!key) console.log("note: secrets/author.key not found; web apps are published unsigned");

const names = existsSync(appsDir) ? readdirSync(appsDir).sort() : [];
for (const name of names) {
  const src = join(appsDir, name);
  if (!statSync(src).isDirectory() || !existsSync(join(src, "manifest.json"))) continue;
  // The site-root _headers rules for these paths live in web/_headers, not in each app.
  const result = buildSite(src, join(outRoot, name), { keyPath: key, runtime: false, headers: false });
  console.log(`apps/${name} -> web/static/apps/${name}: ${result.files.length} files, ${result.signed ? `signed (key ${result.fingerprint})` : "not signed"}`);
}

writeWebRuntime(runtimeOut);
console.log(`runtime -> web/static/_deft/v1`);
