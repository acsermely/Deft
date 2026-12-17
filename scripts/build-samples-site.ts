// Builds build/samples-site: every sample website under samples/ (each with its manifest.json), the apps/ sites
// (localchat, linked from the landing page), and the /_barebone/v1 runtime, for the samples Worker (wrangler.toml).
// Each folder becomes <folder>.app.acsermely.hu; workers/samples.js APPS and the wrangler.toml routes list them.
//   bun scripts/build-samples-site.ts && bunx --bun wrangler deploy
import { cpSync, mkdirSync, readdirSync, rmSync, statSync } from "node:fs";
import { join } from "node:path";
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

console.log(`built ${out}`);
