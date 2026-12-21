/**
 * One Worker, one origin per sample: the first hostname label selects a folder under samples/.
 * contacts.app.acsermely.hu/ → samples/contacts/ (localchat.app.acsermely.hu/ → apps/localchat/). Each sample is a plain website with a web app
 * manifest (and a `barebone` member); Barebone installs it like any site.
 *
 * Path prefixes (/contacts/…) are only for the directory host / workers.dev preview.
 * Those share one origin — do not install more than one sample from that host.
 */

const APPS = {
  contacts: "Contacts",
  files: "Files",
  calendar: "Calendar",
  clock: "Clock",
  "three-tps": "Three TPS — Fireball Duel",
  gallery: "Gallery",
  rss: "RSS Reader",
  "run-tracker": "Run Tracker",
  steps: "Steps",
  weather: "Weather",
  agent: "Agent",
  store: "Store", // lists the others; catalog.json and icons/ come from scripts/build-samples-site.ts
  localchat: "localchat", // apps/localchat, the landing page's "try" app
};

// Not an app: the frame the Agent runs drafts in (apps/draft). Only its own origin will do, so there is no path form.
const DRAFT = "draft";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname.includes("..")) {
      return new Response("Bad path", { status: 400 });
    }

    // Shared design-system runtime, served at the same path on every app host.
    if (url.pathname.startsWith("/_barebone/v1/")) {
      // On a host whose app revalidates (REVALIDATE), the runtime does too, so runtime fixes reach it without waiting a week.
      return withAssetCache(await env.ASSETS.fetch(request), url.pathname, appIdFromHost(url.hostname) ?? "");
    }

    if (url.hostname.toLowerCase().split(".")[0] === DRAFT) {
      const res = await serveApp(env, request, url, DRAFT);
      if (url.pathname !== "/__boot/sw.js") return res;
      const headers = new Headers(res.headers);
      headers.set("Service-Worker-Allowed", "/");
      return new Response(res.body, { status: res.status, headers });
    }

    const appId = appIdFromHost(url.hostname) ?? appIdFromPath(url.pathname);
    if (appId) {
      return serveApp(env, request, url, appId);
    }
    if (url.pathname === "/" || url.pathname === "") {
      return directoryIndex(url);
    }
    return new Response("Not found", { status: 404 });
  },
};

function appIdFromHost(hostname) {
  const host = hostname.toLowerCase().split(":")[0];
  const first = host.split(".")[0];
  return first in APPS ? first : null;
}

function appIdFromPath(pathname) {
  const first = pathname.split("/").filter(Boolean)[0];
  return first && first in APPS ? first : null;
}

async function serveApp(env, request, url, appId) {
  const assetUrl = new URL(url);
  assetUrl.pathname = assetPath(appId, url.pathname);
  const assetRequest = new Request(assetUrl.toString(), request);
  const res = await env.ASSETS.fetch(assetRequest);
  if (res.status !== 404) return withAssetCache(res, assetUrl.pathname, appId);
  if (assetUrl.pathname.endsWith("/")) {
    assetUrl.pathname += "index.html";
    return withAssetCache(await env.ASSETS.fetch(new Request(assetUrl.toString(), request)), assetUrl.pathname, appId);
  }
  return res;
}

// The Store's files are revalidated on every load (no-cache, cheap with ETags): its catalog and scripts change with
// each sample, and a week-old copy on the phone would hide new apps and new behaviour.
const REVALIDATE = new Set(["store", "agent", DRAFT]);

function withAssetCache(res, pathname = "", appId = "") {
  const headers = new Headers(res.headers);
  if (pathname.endsWith("/manifest.json")) {
    headers.set("content-type", "application/manifest+json; charset=utf-8");
    // deft.fyi/i reads the manifest from the browser to preview an install link, so it must be readable cross-origin.
    headers.set("Access-Control-Allow-Origin", "*");
  }
  // Read the type after the manifest rewrite, so manifest.json is never cached either.
  const type = (headers.get("content-type") || "").toLowerCase();
  headers.set(
    "Cache-Control",
    type.includes("text/html") || type.includes("manifest+json")
      ? "no-store"
      : REVALIDATE.has(appId) ? "no-cache" : "public, max-age=604800",
  );
  return new Response(res.body, { status: res.status, statusText: res.statusText, headers });
}

function assetPath(appId, pathname) {
  const prefix = `/${appId}`;
  let rest = pathname || "/";
  if (rest === prefix || rest.startsWith(`${prefix}/`)) {
    rest = rest.slice(prefix.length) || "/";
  }
  if (!rest.startsWith("/")) rest = `/${rest}`;
  return rest === "/" ? `${prefix}/` : `${prefix}${rest}`;
}

function directoryIndex(url) {
  const scheme = url.protocol.replace(":", "");
  const host = url.hostname;
  const port = portPart(url);
  const rows = Object.entries(APPS)
    .map(([id, name]) => {
      const origin = `${scheme}://${id}.${host}${port}`;
      const preview = `${url.origin}/${id}/`;
      return `<li><a href="${origin}/">${name}</a> — <code>${origin}/</code> (launcher)<br/><span class="muted">same-origin preview: <a href="${preview}">${preview}</a></span></li>`;
    })
    .join("\n");
  const html = `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8"/>
  <meta name="viewport" content="width=device-width, initial-scale=1"/>
  <title>Barebone samples</title>
  <style>
    :root { color-scheme: dark; --bb-bg:#14120F; --bb-fg:#F2EADF; --bb-muted:#A8A29E; --bb-accent:#F0784A; --bb-surface:#1E1B17; }
    body { font-family: system-ui, sans-serif; margin: 24px; max-width: 44rem; line-height: 1.45; background: var(--bb-bg); color: var(--bb-fg); }
    a { color: var(--bb-accent); }
    code { font-size: 0.9em; background: var(--bb-surface); padding: 0.1em 0.35em; border-radius: 6px; }
    .muted { color: var(--bb-muted); font-size: 0.85em; }
    li { margin: 12px 0; }
  </style>
</head>
<body>
  <h1>Barebone sample apps</h1>
  <p>Each sample must be its own origin (<code>scheme://host</code>). Install the <strong>subdomain</strong> URLs in the launcher, not the path previews.</p>
  <p>This directory is <code>${url.origin}/</code>. Locally, use <code>http://contacts.localhost:${url.port || "8787"}/</code> and the other first labels.</p>
  <ul>
    ${rows}
  </ul>
</body>
</html>`;
  return new Response(html, {
    headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" },
  });
}

function portPart(url) {
  return url.port && url.port !== "443" && url.port !== "80" ? `:${url.port}` : "";
}
