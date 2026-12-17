#!/usr/bin/env bun
/**
 * Debug sync between this Mac and a debuggable Barebone install.
 *
 *   bun scripts/barebone-link.ts pull clock ./tmp/clock
 *   bun scripts/barebone-link.ts push clock ./tmp/clock
 *
 * Uses `adb exec-out run-as` against app.barebone.debug. Release
 * installs are not reachable this way.
 */
import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync } from "node:fs";
import { join } from "node:path";

const android = join(import.meta.dir, "..", "android");
const props = existsSync(join(android, "local.properties"))
  ? (await Bun.file(join(android, "local.properties")).text())
  : "";
const sdk = props.match(/^sdk\.dir=(.+)$/m)?.[1]?.trim();
const adb = sdk ? join(sdk, "platform-tools", "adb") : "adb";
const pkg = "app.barebone.debug";
const [, , cmd, slug, dest] = process.argv;
if (!cmd || !slug || !dest) {
  console.error("usage: barebone-link.ts pull|push <slug> <dir>");
  process.exit(1);
}
if (!/^[a-z0-9-]{1,40}$/.test(slug)) {
  console.error("bad slug");
  process.exit(1);
}
const remote = `files/barebone/local/${slug}`;
if (cmd === "pull") {
  const result = spawnSync(adb, ["exec-out", "run-as", pkg, "tar", "-C", remote, "-c", "."], { stdio: ["ignore", "pipe", "inherit"] });
  if (result.status !== 0) process.exit(result.status ?? 1);
  // tar -C needs the folder to exist; its errors go to the terminal instead of failing silently.
  mkdirSync(dest, { recursive: true });
  const unpack = spawnSync("tar", ["-C", dest, "-x"], { input: result.stdout, stdio: ["pipe", "inherit", "inherit"] });
  process.exit(unpack.status ?? 1);
}
if (cmd === "push") {
  const packed = spawnSync("tar", ["-C", dest, "-c", "."], { stdio: ["ignore", "pipe", "inherit"] });
  if (packed.status !== 0) process.exit(packed.status ?? 1);
  const mkdir = spawnSync(adb, ["shell", "run-as", pkg, "mkdir", "-p", remote], { stdio: "inherit" });
  if (mkdir.status !== 0) process.exit(mkdir.status ?? 1);
  const result = spawnSync(adb, ["shell", "run-as", pkg, "tar", "-C", remote, "-x"], { input: packed.stdout });
  process.exit(result.status ?? 1);
}
console.error("unknown command");
process.exit(1);
