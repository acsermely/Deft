// Runs the *.test.js unit tests of the hosted sites (samples/, apps/localchat), which import '/_barebone/v1/test.js'
// the way the Agent's app_verify serves it. bun scripts/app-tests.ts [folder ...]
import { cpSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";

const root = resolve(import.meta.dir, "..");
const runtime = join(root, "android/app/src/main/assets/barebone-runtime/v1");
const folders = process.argv.length > 2 ? process.argv.slice(2).map((f) => resolve(f)) : [
  ...readdirSync(join(root, "samples"), { withFileTypes: true }).filter((e) => e.isDirectory()).map((e) => join(root, "samples", e.name)),
  join(root, "apps/localchat"),
];
const { tests } = await import(join(runtime, "test.js"));
const skip = /\/(node_modules|skills)(\/|$)/;
let failed = 0;
let ran = 0;
for (const folder of folders) {
  const names = readdirSync(folder, { recursive: true, encoding: "utf8" }).filter((n) => n.endsWith(".test.js") && !skip.test(`/${n}`));
  if (!names.length) continue;
  // A copy whose absolute imports point at the runtime's files.
  const copy = mkdtempSync(join(tmpdir(), "barebone-app-tests-"));
  try {
    cpSync(folder, copy, { recursive: true, filter: (src) => !skip.test(src) });
    for (const n of readdirSync(copy, { recursive: true, encoding: "utf8" }).filter((x) => x.endsWith(".js"))) {
      const file = join(copy, n);
      writeFileSync(file, readFileSync(file, "utf8").replaceAll("/_barebone/v1/", `${runtime}/`));
    }
    // What a test may fetch from its own folder.
    const realFetch = globalThis.fetch;
    globalThis.fetch = ((u: string | URL) => realFetch(/^(https?|file):/.test(String(u)) ? u : `file://${join(copy, String(u))}`)) as typeof fetch;
    for (const n of names) {
      tests.length = 0;
      await import(join(copy, n));
      for (const t of tests) {
        ran++;
        try { await t.fn(); } catch (e) { failed++; console.error(`FAIL ${folder.slice(root.length + 1)}/${n}: ${t.name}\n  ${(e as Error).message}`); }
      }
    }
    globalThis.fetch = realFetch;
  } finally {
    rmSync(copy, { recursive: true, force: true });
  }
}
console.log(`${ran - failed} of ${ran} app tests passed`);
process.exit(failed || !ran ? 1 : 0);
