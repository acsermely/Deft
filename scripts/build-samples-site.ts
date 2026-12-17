// Builds build/samples-site: the ten sample websites (each with its manifest.json) plus the /_barebone/v1 runtime, for the samples Worker (wrangler.toml).
//   bun scripts/build-samples-site.ts && bunx wrangler deploy
import { cpSync, mkdirSync, readdirSync, rmSync, statSync } from "node:fs";
import { join } from "node:path";
import { writeWebRuntime } from "./web-runtime.ts";

const root = join(import.meta.dir, "..");
const out = join(root, "build/samples-site");
const samples = join(root, "samples");
const SKIP = new Set(["hostile", "barebone-bridge.js"]);

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
for (const name of readdirSync(samples)) {
  if (SKIP.has(name) || name.startsWith(".")) continue;
  const src = join(samples, name);
  if (!statSync(src).isDirectory()) continue;
  cpSync(src, join(out, name), { recursive: true });
}
writeWebRuntime(join(out, "_barebone/v1"));

console.log(`built ${out}`);
