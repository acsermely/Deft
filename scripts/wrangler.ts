#!/usr/bin/env bun
/**
 * Runs wrangler, but only when it is logged in to the project's Cloudflare account (`account_id` in wrangler.toml):
 *   bun scripts/wrangler.ts deploy          (from the folder whose wrangler.toml applies)
 *   bun scripts/wrangler.ts --check         only the account check
 *
 * Wrangler happily deploys to whichever account it is logged in to, and creates a new Worker, project or bucket there
 * when the name is missing. Every deploy path of the repo goes through here.
 */
import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { join } from "node:path";

const root = join(import.meta.dir, "..");
const expected = (Bun.TOML.parse(readFileSync(join(root, "wrangler.toml"), "utf8")) as { account_id?: string }).account_id;

function fail(message: string): never {
  console.error(`Not deployed: ${message}`);
  process.exit(1);
}

if (!expected) fail("wrangler.toml has no account_id.");
// Told which account to use, so a login with several accounts cannot pick another one.
const env = { ...process.env, CLOUDFLARE_ACCOUNT_ID: expected };

const who = spawnSync("bunx", ["--bun", "wrangler", "whoami", "--json"], { encoding: "utf8", env });
let accounts: { id: string }[] = [];
try {
  accounts = JSON.parse(who.stdout).accounts ?? [];
} catch {
  // Logged out, offline or an unreadable answer: no account is known, so the check below refuses.
}
if (!accounts.some((a) => a.id === expected)) {
  const have = accounts.map((a) => a.id).join(", ") || "none (logged out, or Cloudflare could not be reached)";
  fail(`wrangler must be logged in to Cloudflare account ${expected}, but it has: ${have}.\nRun: bunx --bun wrangler login`);
}
console.log(`Cloudflare account ${expected}: ok`);

const args = process.argv.slice(2);
if (args[0] === "--check") process.exit(0);
if (!args.length) fail("no wrangler command given.");
process.exit(spawnSync("bunx", ["--bun", "wrangler", ...args], { stdio: "inherit", env }).status ?? 1);
