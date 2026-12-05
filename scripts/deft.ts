#!/usr/bin/env bun
/**
 * deft keygen | site | verify
 *
 *   bun scripts/deft.ts keygen secrets/author.key
 *   bun scripts/deft.ts site <folder> <out> [--key <keyfile>]
 *   bun scripts/deft.ts verify <folder | https url>
 *
 * site writes an app folder as a plain website: the app's files, deft-package.json (signed when
 * --key is given), the runtime at _deft/v1/, and a _headers file so deft.fyi can read
 * manifest.json and deft-package.json. Host <out> at the origin root: the app uses absolute
 * /_deft/v1/ paths. The phone installs it from https://deft.fyi/i#src=<url-encoded site url>.
 *
 * verify checks deft-package.json, its signature, every listed file's size and sha256 and the path rules,
 * for a built folder or a live site (the URL is the site base).
 */
import { createHash, generateKeyPairSync, sign, verify } from "node:crypto";
import { copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { jcs } from "./jcs.ts";
import { writeWebRuntime } from "./web-runtime.ts";

export const PACKAGE_FILE = "deft-package.json";
const PATH_RULE = /^[a-z0-9._-]+(\/[a-z0-9._-]+)*$/;
const SHA256 = /^[0-9a-f]{64}$/;
/** Top-level names that are never part of an app: the runtime, the package file and the headers file. */
const RESERVED_TOP = new Set(["_deft", PACKAGE_FILE, "_headers"]);
const HEADERS = `/manifest.json\n  Access-Control-Allow-Origin: *\n\n/${PACKAGE_FILE}\n  Access-Control-Allow-Origin: *\n`;

// Mirrors android/app/src/main/java/app/deft/workspace/DeftPaths.kt (MAX_* and HARD_* constants, parse,
// isAllowedFileName, BARE_NAMES, TEXT_EXT, BINARY_EXT). Keep both in step: a site the phone
// refuses should fail here, before it is published.
const MAX_DEPTH = 6;
const MAX_FILES = 256;
const MAX_TEXT_BYTES = 512 * 1024;
// Must match DeftPaths.MAX_BINARY_BYTES: the normal cap for one binary file.
const MAX_BINARY_BYTES = 50 * 1024 * 1024;
// Must match DeftPaths.HARD_PACKAGE_BYTES: the normal total size cap for one app.
const HARD_PACKAGE_BYTES = 200 * 1024 * 1024;
// Caps used when the manifest declares storage.large (DeftPaths.largeCaps). Text files keep the
// normal text cap on the phone; the binary cap and the total cap rise.
// Must match DeftPaths.LARGE_BINARY_BYTES and DeftPaths.LARGE_PACKAGE_MAX_BYTES.
const LARGE_BINARY_BYTES = 200 * 1024 * 1024;
const LARGE_PACKAGE_MAX_BYTES = 2 * 1024 * 1024 * 1024;
const STORAGE_LARGE_ID = "storage.large";
// Must match SiteDownload.kt MAX_ICON_BYTES: the icon is fetched before the user agrees to the install.
const MAX_ICON_BYTES = 2 * 1024 * 1024;
// Must match SiteDownload.kt: redirects are followed by hand, at most 3, and only these codes.
const MAX_REDIRECTS = 3;
const REDIRECT_CODES = new Set([301, 302, 303, 307, 308]);
const TEXT_EXT = new Set(["html", "js", "css", "json", "svg", "txt", "md"]);
const BINARY_EXT = new Set(["png", "webp", "jpg", "jpeg", "gif", "avif", "woff2", "wasm"]);
const BARE_NAMES = new Set(["license", "copying"]);
const ALLOWED_LIST = [...TEXT_EXT, ...BINARY_EXT].sort().map((e) => `.${e}`).join(", ") + ", license and copying (no extension)";

/**
 * The first rule the phone applies to a relative app path that is otherwise well-formed
 * (lowercase, [a-z0-9._-] segments), or null when the phone accepts it. Mirrors DeftPaths.parse.
 * Top-level reserved names are not app files and are filtered out by the callers before this.
 */
export function phonePathProblem(rel: string): string | null {
  const parts = rel.split("/");
  if (parts.length > MAX_DEPTH) return `path deeper than ${MAX_DEPTH} segments`;
  for (const part of parts) {
    if (part.startsWith(".")) return "dotfiles are not allowed";
    if (part.toLowerCase() === "_deft") return "_deft/ is reserved for the Deft runtime (/_deft/v1/); apps cannot use this path";
  }
  const name = parts[parts.length - 1];
  const lower = name.toLowerCase();
  const ext = lower.includes(".") ? lower.slice(lower.lastIndexOf(".") + 1) : "";
  if (BARE_NAMES.has(lower) && !name.includes(".")) return null;
  if (TEXT_EXT.has(ext) || BINARY_EXT.has(ext)) return null;
  return `file type not allowed (allowed: ${ALLOWED_LIST})`;
}

/** manifest.json parsed, or undefined when it is missing or not JSON. */
function readManifestFile(path: string): unknown {
  try {
    return JSON.parse(readFileSync(path, "utf8")) as unknown;
  } catch {
    return undefined;
  }
}

/** Whether the manifest declares the storage.large capability (string or {id} entry). */
function declaresLargeStorage(manifest: unknown): boolean {
  const caps = (manifest as { capabilities?: unknown } | null | undefined)?.capabilities;
  if (!Array.isArray(caps)) return false;
  return caps.some((cap) =>
    cap === STORAGE_LARGE_ID || (typeof cap === "object" && cap !== null && (cap as { id?: unknown }).id === STORAGE_LARGE_ID),
  );
}

/** The icon path the manifest names, as the phone reads it (leading slashes dropped), or null. */
function manifestIcon(manifest: unknown): string | null {
  const icon = (manifest as { icon?: unknown } | null | undefined)?.icon;
  if (typeof icon !== "string") return null;
  const path = icon.replace(/^\/+/, "");
  return path.length > 0 ? path : null;
}

export type BuildOptions = { keyPath?: string; runtime?: boolean; headers?: boolean };
export type BuildResult = { files: string[]; signed: boolean; fingerprint?: string };
type Key = { private: string; public: string };

function keygen(path: string) {
  const { publicKey, privateKey } = generateKeyPairSync("ed25519");
  const priv = privateKey.export({ type: "pkcs8", format: "der" }) as Buffer;
  const pub = publicKey.export({ type: "spki", format: "der" }) as Buffer;
  mkdirSync(join(path, ".."), { recursive: true });
  // Never overwrite a key: losing the old one means no more updates for apps signed with it.
  if (existsSync(path)) throw new Error(`${path} already exists`);
  // The private key is readable by you only.
  writeFileSync(path, JSON.stringify({
    private: Buffer.from(priv).toString("base64"),
    public: Buffer.from(pub).toString("base64"),
  }, null, 2), { mode: 0o600 });
  console.log(`wrote ${path}`);
}

function loadKey(path: string) {
  return JSON.parse(readFileSync(path, "utf8")) as Key;
}

/** First 8 hex digits of the sha256 of the DER public key: a short name for the signing key. */
function keyFingerprint(publicB64: string): string {
  return createHash("sha256").update(Buffer.from(publicB64, "base64")).digest("hex").slice(0, 8);
}

/**
 * The app's files, relative with '/' separators and sorted. Dotfiles and the reserved top-level
 * names are left out; any other path that breaks the path rule is an error naming the file.
 */
function appFiles(dir: string): string[] {
  const out: string[] = [];
  const walk = (current: string, rel: string) => {
    for (const name of readdirSync(current)) {
      if (name.startsWith(".")) continue;
      const childRel = rel ? `${rel}/${name}` : name;
      if (!rel && RESERVED_TOP.has(name)) continue;
      const full = join(current, name);
      if (statSync(full).isDirectory()) walk(full, childRel);
      else out.push(childRel);
    }
  };
  walk(dir, "");
  out.sort();
  for (const rel of out) {
    if (!PATH_RULE.test(rel) || rel.split("/").some((seg) => seg === "." || seg === "..")) {
      throw new Error(
        `cannot publish ${rel}: file and folder names may only use a-z, 0-9, '.', '_' and '-' (lowercase)`,
      );
    }
    const problem = phonePathProblem(rel);
    if (problem) throw new Error(`cannot publish ${rel}: ${problem}`);
  }
  return out;
}

/**
 * The phone's install-time checks on a listing, shared by buildSite (sizes from disk) and verifySite
 * (sizes of the bytes it read): the file count, folder/file clashes, and per-file and total sizes.
 * Text files always get the normal text cap. Binary files get the normal binary cap, or
 * 200 MiB when the manifest declares storage.large (the phone's largeCaps). The total gets the normal
 * 200 MiB cap, or 2 GiB with storage.large. With storage.large the phone accepts these larger sizes on
 * install, after showing the user the install size; without it the phone refuses them. Returns the
 * problems found, in listing order. An oversized icon is not a problem: see listingWarnings.
 */
export function listingProblems(files: { path: string; size: number }[], manifest: unknown): string[] {
  const problems: string[] = [];
  if (files.length > MAX_FILES) problems.push(`${files.length} files; the phone allows ${MAX_FILES} per app`);
  // A path that is also a folder of another entry (a.js and a.js/b.png) cannot be installed.
  const paths = new Set(files.map((f) => f.path));
  for (const { path } of files) {
    const parts = path.split("/");
    for (let i = 1; i < parts.length; i++) {
      const prefix = parts.slice(0, i).join("/");
      if (paths.has(prefix)) problems.push(`${prefix} is both a file and a folder (${path} is inside it)`);
    }
  }
  const large = declaresLargeStorage(manifest);
  let total = 0;
  for (const { path, size } of files) {
    total += size;
    const name = path.slice(path.lastIndexOf("/") + 1);
    const ext = name.includes(".") ? name.slice(name.lastIndexOf(".") + 1).toLowerCase() : "";
    if (BINARY_EXT.has(ext)) {
      const cap = large ? LARGE_BINARY_BYTES : MAX_BINARY_BYTES;
      if (size > cap) {
        problems.push(`${path}: binary asset is ${size} bytes; the phone allows ${cap}${large ? "" : " (apps with storage.large may use more)"}`);
      }
    } else if (size > MAX_TEXT_BYTES) {
      problems.push(`${path}: text file is ${size} bytes; the phone allows ${MAX_TEXT_BYTES}`);
    }
  }
  const totalCap = large ? LARGE_PACKAGE_MAX_BYTES : HARD_PACKAGE_BYTES;
  if (total > totalCap) {
    problems.push(`app is ${total} bytes; the phone allows ${totalCap}${large ? "" : " (declare storage.large for bigger apps)"}`);
  }
  return problems;
}

/**
 * Warnings on a listing that still install: an icon over MAX_ICON_BYTES is installed, but the install
 * sheet does not show it.
 */
export function listingWarnings(files: { path: string; size: number }[], manifest: unknown): string[] {
  const warnings: string[] = [];
  const icon = manifestIcon(manifest);
  const iconEntry = icon === null ? undefined : files.find((f) => f.path === icon);
  if (iconEntry && iconEntry.size > MAX_ICON_BYTES) {
    warnings.push(`warning: icon is ${iconEntry.size} bytes; the install sheet shows icons up to ${MAX_ICON_BYTES} bytes`);
  }
  return warnings;
}

/** Writes `dir` as a site into `out`. Throws on a bad app or a non-empty `out` it did not write. */
export function buildSite(dir: string, out: string, opts: BuildOptions = {}): BuildResult {
  const runtime = opts.runtime ?? true;
  const headers = opts.headers ?? true;
  if (!existsSync(join(dir, "manifest.json"))) throw new Error(`${dir}/manifest.json missing`);
  if (resolve(dir) === resolve(out)) throw new Error("the output folder must not be the app folder");
  // Validate before the output folder is touched: a rejected app must not wipe an earlier build.
  const files = appFiles(dir);
  const listing = files.map((rel) => ({ path: rel, size: statSync(join(dir, rel)).size }));
  const manifestDoc = readManifestFile(join(dir, "manifest.json"));
  const problems = listingProblems(listing, manifestDoc);
  if (problems.length > 0) throw new Error(`cannot publish: ${problems.join("; ")}`);
  for (const warning of listingWarnings(listing, manifestDoc)) console.error(warning);

  if (existsSync(out)) {
    if (!statSync(out).isDirectory()) throw new Error(`${out} exists and is not a folder`);
    if (readdirSync(out).length > 0) {
      if (!existsSync(join(out, PACKAGE_FILE))) {
        throw new Error(`${out} is not empty and has no ${PACKAGE_FILE} from an earlier build; refusing to overwrite it`);
      }
      rmSync(out, { recursive: true, force: true });
    }
  }
  mkdirSync(out, { recursive: true });

  const entries = files.map((rel) => {
    const bytes = readFileSync(join(dir, rel));
    const dest = join(out, rel);
    mkdirSync(dirname(dest), { recursive: true });
    copyFileSync(join(dir, rel), dest);
    return { path: rel, sha256: createHash("sha256").update(bytes).digest("hex"), size: bytes.length };
  });

  if (runtime) writeWebRuntime(join(out, "_deft/v1"));

  const manifest = { deft: 1, files: entries };
  let doc: Record<string, unknown> = { manifest };
  let fingerprint: string | undefined;
  if (opts.keyPath) {
    const key = loadKey(opts.keyPath);
    const signature = sign(null, Buffer.from(jcs(manifest)), {
      key: Buffer.from(key.private, "base64"),
      format: "der",
      type: "pkcs8",
    });
    fingerprint = keyFingerprint(key.public);
    doc = { manifest, publicKey: key.public, signature: Buffer.from(signature).toString("base64") };
  }
  writeFileSync(join(out, PACKAGE_FILE), `${JSON.stringify(doc, null, 2)}\n`);
  if (headers) writeFileSync(join(out, "_headers"), HEADERS);

  return { files, signed: !!opts.keyPath, fingerprint };
}

/**
 * GET for a file on a live site, following redirects by hand (as SiteDownload.open does on the phone):
 * at most MAX_REDIRECTS hops, each on the site's origin and under its base path. Throws when a hop
 * leaves the site, so the caller reports it as a problem.
 */
async function fetchOnSite(url: string, siteUrl: URL): Promise<Response> {
  let current = url;
  for (let hop = 0; ; hop++) {
    const res = await fetch(current, { redirect: "manual" });
    const location = REDIRECT_CODES.has(res.status) ? res.headers.get("location") : null;
    if (location === null) return res;
    await res.body?.cancel();
    if (hop >= MAX_REDIRECTS) throw new Error(`more than ${MAX_REDIRECTS} redirects`);
    const next = new URL(location, current);
    if (next.origin !== siteUrl.origin) throw new Error(`redirected to another site (${next.origin})`);
    if (!next.pathname.startsWith(siteUrl.pathname)) throw new Error(`redirected outside the site path (${next.pathname})`);
    current = next.href;
  }
}

/** Checks a built folder or a live site (URL is the site base). Returns the problems found. */
async function verifySite(target: string): Promise<{ problems: string[]; warnings?: string[]; signedBy?: string }> {
  const problems: string[] = [];
  const warnings: string[] = [];
  const isUrl = /^https?:\/\//.test(target);
  const base = target.endsWith("/") ? target : `${target}/`;
  const siteUrl = isUrl ? new URL(base) : undefined;
  const read = async (rel: string): Promise<Buffer | null> => {
    if (!siteUrl) {
      const full = join(target, rel);
      return existsSync(full) ? readFileSync(full) : null;
    }
    const res = await fetchOnSite(`${base}${rel}`, siteUrl);
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`HTTP ${res.status} for ${rel}`);
    return Buffer.from(await res.arrayBuffer());
  };

  let raw: Buffer | null;
  try {
    raw = await read(PACKAGE_FILE);
  } catch (err) {
    return { problems: [`cannot fetch ${PACKAGE_FILE}: ${(err as Error).message}`] };
  }
  if (!raw) return { problems: [`missing ${PACKAGE_FILE}`] };
  let doc: { manifest?: { files?: unknown }; publicKey?: unknown; signature?: unknown };
  try {
    doc = JSON.parse(raw.toString("utf8"));
  } catch {
    return { problems: [`${PACKAGE_FILE} is not valid JSON`] };
  }
  const manifest = doc.manifest as { files?: unknown } | undefined;
  if (!manifest || typeof manifest !== "object" || !Array.isArray(manifest.files)) {
    return { problems: [`${PACKAGE_FILE} has no manifest.files list`] };
  }

  let signedBy: string | undefined;
  const hasKey = doc.publicKey !== undefined;
  const hasSig = doc.signature !== undefined;
  if (hasKey !== hasSig || (hasKey && (typeof doc.publicKey !== "string" || typeof doc.signature !== "string"))) {
    problems.push(`${PACKAGE_FILE} needs both publicKey and signature, or neither`);
  } else if (hasKey) {
    let ok = false;
    try {
      ok = verify(
        null,
        Buffer.from(jcs(manifest)),
        { key: Buffer.from(doc.publicKey as string, "base64"), format: "der", type: "spki" },
        Buffer.from(doc.signature as string, "base64"),
      );
    } catch {
      ok = false;
    }
    if (!ok) problems.push("bad signature");
    else signedBy = keyFingerprint(doc.publicKey as string);
  }

  const seen = new Set<string>();
  const listed: { path: string; sha256: string; size: number }[] = [];
  for (const entry of manifest.files as unknown[]) {
    const e = entry as { path?: unknown; sha256?: unknown; size?: unknown };
    const path = typeof e?.path === "string" ? e.path : "";
    const sha = typeof e?.sha256 === "string" ? e.sha256 : "";
    const size = e?.size;
    if (path === "") {
      problems.push(`empty path in ${PACKAGE_FILE}`);
      continue;
    }
    if (!PATH_RULE.test(path) || path.split("/").some((seg) => seg === "." || seg === "..")) {
      problems.push(`bad path in ${PACKAGE_FILE}: ${JSON.stringify(path)}`);
      continue;
    }
    if (RESERVED_TOP.has(path.split("/")[0])) {
      problems.push(`${path} is not an app file`);
      continue;
    }
    const phoneProblem = phonePathProblem(path);
    if (phoneProblem) {
      problems.push(`${path}: ${phoneProblem}`);
      continue;
    }
    if (!SHA256.test(sha)) {
      problems.push(`bad sha256 for ${path}`);
      continue;
    }
    if (typeof size !== "number" || !Number.isInteger(size) || size < 0) {
      problems.push(`bad size for ${path}: must be a non-negative integer`);
      continue;
    }
    if (seen.has(path)) {
      problems.push(`duplicate path ${path}`);
      continue;
    }
    seen.add(path);
    listed.push({ path, sha256: sha, size });
  }
  if (!seen.has("manifest.json")) problems.push(`${PACKAGE_FILE} does not list manifest.json`);

  // The limits are checked on the bytes read here, not on the listed sizes. A file that could not be
  // read keeps its listed size, so the limits still see it.
  const sizes: { path: string; size: number }[] = [];
  let manifestBytes: Buffer | null = null;
  for (const { path, sha256, size } of listed) {
    let bytes: Buffer | null;
    try {
      bytes = await read(path);
    } catch (err) {
      problems.push(`cannot fetch ${path}: ${(err as Error).message}`);
      sizes.push({ path, size });
      continue;
    }
    if (!bytes) {
      problems.push(`missing ${path}`);
      sizes.push({ path, size });
      continue;
    }
    if (path === "manifest.json") manifestBytes = bytes;
    sizes.push({ path, size: bytes.length });
    if (bytes.length !== size) problems.push(`size mismatch ${path}: manifest says ${size}, file is ${bytes.length} bytes`);
    if (createHash("sha256").update(bytes).digest("hex") !== sha256) problems.push(`hash mismatch ${path}`);
  }
  let manifestDoc: unknown;
  if (manifestBytes) {
    try {
      manifestDoc = JSON.parse((manifestBytes as Buffer).toString("utf8")) as unknown;
    } catch {
      manifestDoc = undefined;
    }
  }
  problems.push(...listingProblems(sizes, manifestDoc));
  warnings.push(...listingWarnings(sizes, manifestDoc));
  return { problems, warnings, signedBy };
}

async function main(cmd: string | undefined, args: string[]) {
  if (cmd === "keygen") return keygen(args[0] || "secrets/author.key");
  if (cmd === "site") {
    const keyAt = args.indexOf("--key");
    const key = keyAt >= 0 ? args[keyAt + 1] : undefined;
    if (keyAt >= 0 && !key) throw new Error("--key needs a key file");
    const positional = keyAt >= 0 ? args.filter((_, i) => i !== keyAt && i !== keyAt + 1) : args;
    const [folder, out] = positional;
    if (!folder || !out || positional.length !== 2) throw new Error("usage: deft.ts site <folder> <out> [--key <keyfile>]");
    const result = buildSite(folder, out, { keyPath: key });
    for (const file of result.files) console.log(`  ${file}`);
    console.log(`  _deft/v1/ (runtime)`);
    console.log(`  ${PACKAGE_FILE}`);
    console.log("  _headers");
    console.log(
      result.signed
        ? `wrote ${out}: ${result.files.length} app files, signed with key ${result.fingerprint}`
        : `wrote ${out}: ${result.files.length} app files, not signed`,
    );
    return;
  }
  if (cmd === "verify") {
    const target = args[0];
    if (!target) throw new Error("usage: deft.ts verify <folder | https url>");
    const { problems, warnings = [], signedBy } = await verifySite(target);
    if (problems.length > 0) {
      for (const p of problems) console.error(`FAIL: ${p}`);
      process.exit(1);
    }
    for (const w of warnings) console.error(w);
    console.log(signedBy ? `verify ok (signed, key ${signedBy})` : "verify ok (not signed)");
    return;
  }
  throw new Error("usage: deft.ts keygen | site | verify");
}

if (import.meta.main) {
  const [, , cmd, ...args] = process.argv;
  main(cmd, args).catch((err) => {
    console.error(err instanceof Error ? err.message : err);
    process.exit(1);
  });
}
