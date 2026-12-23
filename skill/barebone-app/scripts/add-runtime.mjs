#!/usr/bin/env node
// Copies the Barebone runtime (/_barebone/v1: the JS modules, the stylesheets and a static theme.css) into a website's
// folder, as <site>/_barebone/v1. A website ships its own copy: the launcher serves the runtime only to apps made on
// the phone. Host the site at the root of its origin so /_barebone/v1/ resolves.
// Usage: node <skill>/scripts/add-runtime.mjs <site-folder>
import { cpSync, existsSync, mkdirSync, statSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const runtime = join(dirname(fileURLToPath(import.meta.url)), "..", "runtime", "v1");
const site = process.argv[2];
if (!site || !statSync(site, { throwIfNoEntry: false })?.isDirectory()) {
  console.error("usage: node <skill>/scripts/add-runtime.mjs <site-folder>");
  process.exit(1);
}
if (!existsSync(runtime)) {
  console.error(`runtime not found at ${runtime}; the skill folder is incomplete`);
  process.exit(1);
}
const dest = join(site, "_barebone", "v1");
mkdirSync(dest, { recursive: true });
cpSync(runtime, dest, { recursive: true });
console.log(`wrote ${dest}`);
