// Builds build/samples-site: every sample website under samples/ (each with its manifest.json), the apps/ sites
// (localchat, linked from the landing page), and the /_barebone/v1 runtime, for the samples Worker (wrangler.toml).
// Each folder becomes <folder>.app.acsermely.hu; workers/samples.js APPS and the wrangler.toml routes list them.
//   bun scripts/build-samples-site.ts && bun scripts/wrangler.ts deploy
import { cpSync, mkdirSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { storeCatalog } from "./store-catalog.ts";
import { writeWebRuntime } from "./web-runtime.ts";

const root = join(import.meta.dir, "..");
const out = join(root, "build/samples-site");
const samples = join(root, "samples");
const SKIP = new Set(["barebone-bridge.js"]);
// Unit tests and their fixtures stay out of the hosted site.
const notTest = (src: string) => !/\.test\.js$|\/vectors\.json$/.test(src);

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
for (const name of readdirSync(samples)) {
  if (SKIP.has(name) || name.startsWith(".")) continue;
  const src = join(samples, name);
  if (!statSync(src).isDirectory()) continue;
  cpSync(src, join(out, name), { recursive: true });
}
for (const name of ["localchat"]) {
  cpSync(join(root, "apps", name), join(out, name), { recursive: true, filter: notTest });
}
writeWebRuntime(join(out, "_barebone/v1"));

// The frame the Agent runs unfinished apps in: draft.app.acsermely.hu for Preview and check.app.acsermely.hu for its
// checks, origins of their own (see apps/draft).
cpSync(join(root, "apps/draft"), join(out, "draft"), { recursive: true });
// The Agent lints in the page, with the launcher's own linter bundle and bridge catalog.
const assets = join(root, "android/app/src/main/assets");
cpSync(join(assets, "lint/barebone-lint.js"), join(out, "agent/barebone-lint.js"));
cpSync(join(assets, "agent/bridge-catalog.json"), join(out, "agent/bridge-catalog.json"));

// The Store sample lists every other sample: its catalog and icons are generated here, not kept in samples/store/.
const store = storeCatalog(samples);
if (store.problems.length) throw new Error(`store catalog:\n${store.problems.join("\n")}`);
mkdirSync(join(out, "store/icons"), { recursive: true });
for (const icon of store.icons) cpSync(icon.file, join(out, "store", icon.as));
writeFileSync(join(out, "store/catalog.json"), JSON.stringify({ apps: store.apps }, null, 2) + "\n");

console.log(`built ${out}`);
