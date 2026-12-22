// The Store sample's catalog: one entry per sample website under samples/, read from its web app manifest.
// build-samples-site.ts writes it to build/samples-site/store/catalog.json and copies each icon to store/icons/, so
// the store page needs no cross-origin requests. check.ts calls storeCatalog() so a sample without a description or
// icon fails the gate instead of showing up blank in the store.
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";

/** Where the samples Worker serves each sample: <id>.app.acsermely.hu (wrangler.toml routes, workers/samples.js). */
export const SAMPLES_DOMAIN = "app.acsermely.hu";
/** Folders under samples/ that are not apps for the store: the store itself and loose files. */
const NOT_LISTED = new Set(["store"]);

export type StoreEntry = {
  id: string;
  name: string;
  description: string;
  /** Relative to the store page: icons/<id>.<ext>. */
  icon: string;
  /** The address the launcher installs, with a trailing slash (barebone.dev/i only previews folder addresses). */
  url: string;
  /** https://barebone.dev/i#src=<url>: tapped in Barebone it opens the install sheet, elsewhere the install page. */
  install: string;
  capabilities: { id: string; reason: string }[];
};

export type StoreCatalog = { apps: StoreEntry[]; problems: string[]; icons: { id: string; file: string; as: string }[] };

export function storeCatalog(samplesDir: string): StoreCatalog {
  const apps: StoreEntry[] = [];
  const problems: string[] = [];
  const icons: StoreCatalog["icons"] = [];
  for (const id of readdirSync(samplesDir).sort()) {
    const dir = join(samplesDir, id);
    if (NOT_LISTED.has(id) || id.startsWith(".") || !statSync(dir).isDirectory()) continue;
    const manifestPath = join(dir, "manifest.json");
    if (!existsSync(manifestPath)) continue; // check.ts reports the missing manifest itself
    let m: Record<string, any>;
    try {
      m = JSON.parse(readFileSync(manifestPath, "utf8"));
    } catch {
      continue;
    }
    const name = typeof m.name === "string" ? m.name : "";
    const description = typeof m.description === "string" ? m.description.trim() : "";
    if (!description) problems.push(`${id}: manifest needs a description (the store shows it)`);
    else if (description.length > 90) problems.push(`${id}: description must be at most 90 characters (is ${description.length})`);
    const iconSrc = Array.isArray(m.icons) ? m.icons.find((i: any) => typeof i?.src === "string")?.src : undefined;
    const iconFile = iconSrc ? join(dir, iconSrc) : "";
    if (!iconSrc || !existsSync(iconFile)) {
      problems.push(`${id}: manifest needs an icon file (the store shows it)`);
      continue;
    }
    const as = `icons/${id}${iconSrc.slice(iconSrc.lastIndexOf("."))}`;
    icons.push({ id, file: iconFile, as });
    const url = `https://${id}.${SAMPLES_DOMAIN}/`;
    const caps = Array.isArray(m.barebone?.capabilities) ? m.barebone.capabilities : [];
    apps.push({
      id,
      name,
      description,
      icon: as,
      url,
      install: `https://barebone.dev/i#src=${encodeURIComponent(url)}`,
      capabilities: caps.map((c: any) => ({ id: String(c?.id ?? ""), reason: String(c?.reason ?? "") })),
    });
  }
  return { apps, problems, icons };
}
