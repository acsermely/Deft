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
 * Also validates the samples' web app manifests (their `barebone` member) against the bridge catalog.
 * The hostile suite is part of the instrumented tests.
 */

import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { spawnSync } from "node:child_process";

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

run("unit tests", [gradle(), ":app:testDebugUnitTest"], android);
const lintDir = join(root, "tools/barebone-lint");
run("barebone-lint dependencies", ["bun", "install", "--frozen-lockfile"], lintDir);
run("barebone-lint", ["bun", "test"], lintDir);
checkLintBundle(lintDir);
run("runtime", ["bun", "test"], join(root, "tools/barebone-runtime"));
run("barebone-design generated files", ["bun", "tools/barebone-design/build.js", "--check"], root);
run("bridge docs tests", ["bun", "test", "./scripts/build-bridge-docs.test.ts"], root);
run("bridge docs generated", ["bun", "scripts/build-bridge-docs.ts", "--check"], root);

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

const samplesDir = join(root, "samples");
const skipNames = new Set(["catalog.json", "barebone-bridge.js"]);
const apps = existsSync(samplesDir)
  ? readdirSync(samplesDir).filter((name) => {
      if (skipNames.has(name) || name.startsWith(".")) return false;
      const full = join(samplesDir, name);
      return statSync(full).isDirectory();
    })
  : [];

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
  for (const id of apps) {
    if (id === "hostile") continue;
    const manifestPath = join(samplesDir, id, "manifest.json");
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
      }
    }
    if (!/<link[^>]+rel="manifest"/.test(readFileSync(join(samplesDir, id, "index.html"), "utf8"))) {
      failures.push(`${id}: index.html has no manifest link`);
      console.log(`FAIL ${id}: index.html needs <link rel="manifest">`);
    }
    if (failures.every((f) => !f.startsWith(`${id}:`))) {
      console.log(`ok ${id}`);
    }
  }
} else {
  console.log("\n==> sample manifests skipped (no bridge-catalog.json yet)");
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
