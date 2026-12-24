#!/usr/bin/env bun
/**
 * Local gate. No CI.
 *
 *   bun scripts/check.ts            unit, lint, runtime and sample checks
 *   bun scripts/check.ts --device   also instrumented tests on the connected device
 *
 * Instrumented tests replace the debug app on the device, and after the run Gradle can
 * uninstall it, wiping its private storage (local apps, grants, config). That is why
 * they never run just because a phone is plugged in.
 * Also validates the hosted sites' web app manifests (samples/* and apps/localchat; their `barebone` member) against the
 * bridge catalog, and lints every site with barebone-lint the way the device lints an app: any lint error fails.
 * The hostile suite is part of the instrumented tests (HostileTest writes its pages itself).
 */

import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { spawnSync } from "node:child_process";
import { run as bareboneLint } from "../tools/barebone-lint/src/index.js";
import { storeCatalog } from "./store-catalog.ts";
import { themeCss } from "./web-runtime.ts";

const root = resolve(import.meta.dir, "..");
const android = join(root, "android");
const failures: string[] = [];

function run(label: string, cmd: string[], cwd: string, allowFail = false): { ok: boolean; stdout: string } {
  console.log(`\n==> ${label}`);
  const result = spawnSync(cmd[0], cmd.slice(1), {
    cwd,
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  });
  const stdout = `${result.stdout ?? ""}${result.stderr ?? ""}`;
  process.stdout.write(stdout);
  const ok = result.status === 0;
  if (!ok && !allowFail) failures.push(label);
  return { ok, stdout };
}

function adbBinary(): string {
  const fromEnv = [process.env.ANDROID_HOME, process.env.ANDROID_SDK_ROOT]
    .filter((dir): dir is string => !!dir)
    .map((dir) => join(dir, "platform-tools", "adb"));
  const props = join(android, "local.properties");
  const fromProps: string[] = [];
  if (existsSync(props)) {
    const match = readFileSync(props, "utf8").match(/^sdk\.dir=(.+)$/m);
    if (match) fromProps.push(join(match[1].trim(), "platform-tools", "adb"));
  }
  const home = process.env.HOME ?? "";
  const candidates = [
    ...fromProps,
    ...fromEnv,
    join(home, "Library/Android/sdk/platform-tools/adb"),
    "adb",
  ];
  return candidates.find((bin) => bin === "adb" || existsSync(bin)) ?? "adb";
}

function adbDevices(): string[] {
  const result = spawnSync(adbBinary(), ["devices"], { encoding: "utf8" });
  if (result.status !== 0) return [];
  return (result.stdout ?? "")
    .split("\n")
    .slice(1)
    .map((line) => line.trim())
    .filter((line) => line.endsWith("\tdevice"))
    .map((line) => line.split("\t")[0]);
}

function gradle(): string {
  const wrapper = join(android, "gradlew");
  return existsSync(wrapper) ? wrapper : "gradle";
}

run("unit tests", [gradle(), "testDebugUnitTest"], android);
const lintDir = join(root, "tools/barebone-lint");
run("barebone-lint dependencies", ["bun", "install", "--frozen-lockfile"], lintDir);
run("barebone-lint", ["bun", "test"], lintDir);
checkLintBundle(lintDir);
run("runtime", ["bun", "test"], join(root, "tools/barebone-runtime"));
run("app unit tests", ["bun", "scripts/app-tests.ts"], root);
run("barebone-design generated files", ["bun", "tools/barebone-design/build.js", "--check"], root);
run("bridge docs tests", ["bun", "test", "./scripts/build-bridge-docs.test.ts"], root);
run("bridge docs generated", ["bun", "scripts/build-bridge-docs.ts", "--check"], root);
run("app skill tests", ["bun", "test", "./scripts/build-app-skill.test.ts"], root);
run("agent loop tests", ["bun", "test", "./scripts/agent-loop.test.ts"], root);
run("agent tools tests", ["bun", "test", "./scripts/agent-tools.test.ts"], root);
run("draft mock tests", ["bun", "test", "./scripts/draft-mock.test.ts"], root);
run("web Agent skills copy", ["bun", "scripts/build-agent-skills.ts", "--check"], root);

console.log("\n==> desktop theme.css");
if (readFileSync(join(root, "desktop/assets/theme.css"), "utf8") !== themeCss()) {
  failures.push("desktop theme.css");
  console.log("FAIL: stale; run bun scripts/web-runtime.ts <folder> and copy its _barebone/v1/theme.css to desktop/assets/");
}

const devices = adbDevices();
if (!process.argv.includes("--device")) {
  console.log("\n==> instrumented tests skipped (pass --device; it can wipe the debug app's data)");
} else if (devices.length === 0) {
  console.log("\n==> instrumented tests skipped (no adb device)");
} else {
  console.log(`\n==> adb devices: ${devices.join(", ")}`);
  run(
    "instrumented tests",
    [gradle(), "connectedDebugAndroidTest", "-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true"],
    android,
  );
}

// Every hosted site: each folder under samples/, plus the apps/ sites build-samples-site.ts publishes. id -> folder.
const samplesDir = join(root, "samples");
const sites = new Map<string, string>();
if (existsSync(samplesDir)) {
  for (const name of readdirSync(samplesDir)) {
    const full = join(samplesDir, name);
    if (!name.startsWith(".") && statSync(full).isDirectory()) sites.set(name, full);
  }
}
for (const name of ["localchat"]) sites.set(name, join(root, "apps", name));

// Kept in step with the launcher's install sheet: a reason is shown as is, so it must say something and fit.
const REASON_MIN = 10;
const REASON_MAX = 140;

const catalogPath = join(root, "android/app/src/main/assets/agent/bridge-catalog.json");
if (existsSync(catalogPath)) {
  console.log("\n==> sample manifests");
  let catalog: { capabilities?: Record<string, unknown> };
  try {
    catalog = JSON.parse(readFileSync(catalogPath, "utf8"));
  } catch (err) {
    failures.push("bridge-catalog.json parse");
    console.log(`FAIL: cannot parse ${catalogPath}: ${err}`);
    catalog = {};
  }
  const known = new Set(Object.keys(catalog.capabilities ?? {}));
  for (const [id, dir] of sites) {
    const manifestPath = join(dir, "manifest.json");
    if (!existsSync(manifestPath)) {
      failures.push(`${id}: missing manifest.json`);
      console.log(`FAIL ${id}: missing manifest.json`);
      continue;
    }
    let manifest: Record<string, unknown>;
    try {
      manifest = JSON.parse(readFileSync(manifestPath, "utf8"));
    } catch (err) {
      failures.push(`${id}: invalid JSON`);
      console.log(`FAIL ${id}: ${err}`);
      continue;
    }
    const barebone = manifest.barebone;
    if (typeof manifest.name !== "string" || !manifest.name) {
      failures.push(`${id}: manifest has no name`);
      console.log(`FAIL ${id}: web app manifest needs a name`);
    }
    if (barebone !== undefined && (typeof barebone !== "object" || barebone === null || Array.isArray(barebone))) {
      failures.push(`${id}: barebone member is not an object`);
      console.log(`FAIL ${id}: the barebone member must be an object`);
      continue;
    }
    const caps = Array.isArray((barebone as { capabilities?: unknown } | undefined)?.capabilities)
      ? ((barebone as { capabilities: unknown[] }).capabilities)
      : [];
    for (const cap of caps) {
      const capId = typeof cap === "object" && cap && "id" in cap ? String((cap as { id: unknown }).id) : "";
      const reason = typeof cap === "object" && cap && "reason" in cap ? (cap as { reason: unknown }).reason : "";
      if (!capId || (known.size > 0 && !known.has(capId))) {
        failures.push(`${id}: unknown capability ${capId}`);
        console.log(`FAIL ${id}: unknown capability '${capId}'`);
      } else if (typeof reason !== "string" || !reason.trim()) {
        failures.push(`${id}: capability ${capId} has no reason`);
        console.log(`FAIL ${id}: capability '${capId}' needs a reason`);
      } else if (reason.length < REASON_MIN || reason.length > REASON_MAX) {
        failures.push(`${id}: capability ${capId} reason is ${reason.length} characters`);
        console.log(`FAIL ${id}: capability '${capId}' reason must be ${REASON_MIN}-${REASON_MAX} characters (is ${reason.length})`);
      }
    }
    if (!/<link[^>]+rel="manifest"/.test(readFileSync(join(dir, "index.html"), "utf8"))) {
      failures.push(`${id}: index.html has no manifest link`);
      console.log(`FAIL ${id}: index.html needs <link rel="manifest">`);
    }
    if (failures.every((f) => !f.startsWith(`${id}:`))) {
      console.log(`ok ${id}`);
    }
  }
  // The Store sample lists the others from their manifests (scripts/store-catalog.ts).
  const store = storeCatalog(samplesDir);
  for (const p of store.problems) {
    failures.push(`store catalog: ${p}`);
    console.log(`FAIL store catalog: ${p}`);
  }
  if (!store.problems.length) console.log(`ok store catalog (${store.apps.length} apps)`);
  lintSites(catalog);
} else {
  console.log("\n==> sample manifests and lint skipped (no bridge-catalog.json yet)");
}

// The same files the CLI (tools/barebone-lint/cli.js) reads: every text file under the site folder.
function siteFiles(dir: string): Record<string, string> {
  const files: Record<string, string> = {};
  const walk = (d: string, prefix: string) => {
    for (const e of readdirSync(d, { withFileTypes: true })) {
      const rel = prefix ? `${prefix}/${e.name}` : e.name;
      // Same skip as the CLI: samples/agent/skills is the generated docs copy (scripts/build-agent-skills.ts), not app code.
      if (e.isDirectory()) { if (rel !== "skills" || !existsSync(join(d, e.name, "index.json"))) walk(join(d, e.name), rel); }
      else if (/\.(html?|css|js|mjs|json|toml|md|txt|svg)$/i.test(e.name)) files[rel] = readFileSync(join(d, e.name), "utf8");
    }
  };
  walk(dir, "");
  return files;
}

function lintSites(catalog: object) {
  console.log("\n==> sample lint");
  for (const [id, dir] of sites) {
    const diags = bareboneLint({ files: siteFiles(dir), catalog }) as { id: string; severity: string; path: string; line: number; col: number; message: string }[];
    const errors = diags.filter((d) => d.severity === "error");
    const warns = diags.filter((d) => d.severity === "warn").length;
    if (errors.length) {
      failures.push(`${id}: ${errors.length} lint errors`);
      for (const d of errors) console.log(`FAIL ${id}/${d.path}:${d.line}:${d.col} ${d.id} ${d.message}`);
    } else {
      console.log(`ok ${id} (${warns} warnings; bun tools/barebone-lint/cli.js <folder> lists them)`);
    }
  }
}

function checkLintBundle(lintDir: string) {
  console.log("\n==> barebone-lint bundle");
  const committedPath = join(root, "android/app/src/main/assets/lint/barebone-lint.js");
  if (!existsSync(committedPath)) {
    failures.push("barebone-lint bundle missing");
    console.log("FAIL: committed barebone-lint.js is missing");
    return;
  }
  const freshDir = mkdtempSync(join(tmpdir(), "barebone-lint-"));
  const freshPath = join(freshDir, "barebone-lint.js");
  const built = run(
    "barebone-lint bundle",
    ["bun", "build", "src/browser.js", "--outfile", freshPath, "--target", "browser", "--minify"],
    lintDir,
  );
  try {
    if (!built.ok) return;
    const committed = readFileSync(committedPath);
    const fresh = readFileSync(freshPath);
    if (!committed.equals(fresh)) {
      failures.push("barebone-lint bundle differs from a fresh build");
      console.log("FAIL: committed android/app/src/main/assets/lint/barebone-lint.js differs from a fresh build");
    } else {
      console.log("ok barebone-lint bundle matches");
    }
  } finally {
    rmSync(freshDir, { recursive: true, force: true });
  }
}

if (failures.length === 0) {
  console.log("\nPASS");
  process.exit(0);
}
console.log("\nFAIL");
for (const f of failures) console.log(`  - ${f}`);
process.exit(1);
