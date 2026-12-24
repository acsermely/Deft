#!/usr/bin/env bun
/**
 * The key that signs Barebone's Mac library and its updates. Every web app's launcher has the public half built in and loads nothing
 * else, so losing the key means new launchers, and macOS asking for every permission again.
 *
 *   bun scripts/mac-signing.ts new-key [file]        make a key; refuses when the file exists
 *   bun scripts/mac-signing.ts public [file]         print the public half (base64)
 *   bun scripts/mac-signing.ts sign <library> [file] write <library>.sig
 *
 *   bun scripts/mac-signing.ts update <zip> <version> [file]   print what installed copies read to find an update
 *
 * The key file is $BAREBONE_SIGNING_KEY or ~/.deft-keys/mac-signing.pem unless one is given. Keep a copy somewhere safe, never in git.
 */
import { createHash, createPrivateKey, createPublicKey, generateKeyPairSync, sign } from "node:crypto";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";

const [command, ...args] = process.argv.slice(2);
const input = command === "sign" || command === "update" ? args.shift() : undefined;
const version = command === "update" ? args.shift() : undefined;
const file = args[0] ?? process.env.BAREBONE_SIGNING_KEY ?? join(homedir(), ".deft-keys/mac-signing.pem");

function key() {
  try {
    return createPrivateKey(readFileSync(file));
  } catch (e) {
    console.error(`No usable signing key at ${file} (${(e as Error).message}).`);
    process.exit(1);
  }
}

if (command === "new-key") {
  mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
  const pem = generateKeyPairSync("ed25519").privateKey.export({ type: "pkcs8", format: "pem" });
  // "wx" fails when the file exists: an overwritten key cannot be brought back.
  writeFileSync(file, pem, { mode: 0o600, flag: "wx" });
  console.log(`Made ${file}. Keep a copy somewhere safe.`);
} else if (command === "public") {
  // The raw key is the last 32 bytes of its DER form.
  console.log(createPublicKey(key()).export({ type: "spki", format: "der" }).subarray(-32).toString("base64"));
} else if (command === "sign" && input) {
  writeFileSync(`${input}.sig`, sign(null, readFileSync(input), key()));
} else if (command === "update" && input && version) {
  const sha256 = createHash("sha256").update(readFileSync(input)).digest("hex");
  // desktop/src/update.rs checks the same text. The version is in it, so an old release cannot pass as a new one.
  const signature = sign(null, Buffer.from(`barebone-mac-update ${version} ${sha256}`), key()).toString("base64");
  console.log(JSON.stringify({ version, sha256, signature }));
} else {
  console.error("usage: bun scripts/mac-signing.ts new-key [file] | public [file] | sign <library> [file] | update <zip> <version> [file]");
  process.exit(2);
}
