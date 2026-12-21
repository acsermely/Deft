// Usage: bun tools/barebone-lint/cli.js <appDir> [--profile app|theme] [--json]
// Lints every text file under appDir with the same rules the launcher runs on the device.
// Prints "path:line:col severity ID message", then a count line. Exit 1 if any error, else 0.
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { run } from "./src/index.js";

const TEXT = /\.(html?|css|js|mjs|json|toml|md|txt|svg)$/i;
const args = process.argv.slice(2);
const json = args.includes("--json");
const pi = args.indexOf("--profile");
const profile = pi >= 0 ? args[pi + 1] : undefined;
const dir = args.find((a, i) => !a.startsWith("--") && args[i - 1] !== "--profile");
if (!dir || !statSync(dir, { throwIfNoEntry: false })?.isDirectory()) {
  console.error("usage: bun tools/barebone-lint/cli.js <appDir> [--profile app|theme] [--json]");
  process.exit(2);
}

const root = resolve(dir);
const files = {};
const walk = (d) => {
  for (const e of readdirSync(d, { withFileTypes: true })) {
    const p = join(d, e.name);
    // samples/agent/skills is a generated copy of the agent docs (scripts/build-agent-skills.ts): Markdown plus the
    // barebone-design templates, which are example pages for other apps, not part of this app. Not linted here.
    if (e.isDirectory()) { if (!(d === root && e.name === "skills" && existsSync(join(p, "index.json")))) walk(p); }
    else if (TEXT.test(e.name)) files[relative(root, p).split(sep).join("/")] = readFileSync(p, "utf8");
  }
};
walk(root);

// The device passes the bridge catalog too (BareboneLintEngine): FL201-FL203 and FL208-FL209 need it.
// scripts/build-bridge-docs.ts writes android/app/src/main/assets/agent/bridge-catalog.json.
const catalogPath = join(dirname(fileURLToPath(import.meta.url)), "../../android/app/src/main/assets/agent/bridge-catalog.json");
const catalog = existsSync(catalogPath) ? JSON.parse(readFileSync(catalogPath, "utf8")) : undefined;
const diags = run({ files, profile, catalog });
const errors = diags.filter((d) => d.severity === "error").length;
const warns = diags.filter((d) => d.severity === "warn").length;
if (json) console.log(JSON.stringify(diags, null, 2));
else {
  for (const d of diags) console.log(`${d.path}:${d.line}:${d.col} ${d.severity} ${d.id} ${d.message}`);
  console.log(`${errors} errors, ${warns} warnings, ${diags.length - errors - warns} info`);
}
process.exit(errors ? 1 : 0);
