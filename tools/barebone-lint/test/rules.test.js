import { expect, test } from "bun:test";
import { run, BACKGROUND_TRIGGERS } from "../src/index.js";
import "../src/browser.js";

const catalog = {
  capabilities: {
    alarms: { summary: "Schedule reminders" },
    "notifications.post": { summary: "Post notifications" },
  },
};

function lint(files, extra = {}) {
  return run({
    files,
    profile: extra.profile ?? "myapp",
    catalog: extra.catalog,
    limits: extra.limits,
  });
}

function ofId(diags, id) {
  return diags.filter((d) => d.id === id);
}

test("exposes bareboneLint.run on the global", () => {
  expect(typeof globalThis.bareboneLint.run).toBe("function");
  expect(globalThis.bareboneLint.run).toBe(run);
});

test("sorts diagnostics by path, line, col, id", () => {
  const diags = lint({
    "b.js": "eval(1)\n",
    "a.js": "el.innerHTML = 1\nnew Function('x')\n",
  });
  const keys = diags.map((d) => [d.path, d.line, d.col, d.id]);
  const sorted = [...keys].sort((a, b) => {
    if (a[0] !== b[0]) return a[0] < b[0] ? -1 : 1;
    if (a[1] !== b[1]) return a[1] - b[1];
    if (a[2] !== b[2]) return a[2] - b[2];
    return a[3] < b[3] ? -1 : a[3] > b[3] ? 1 : 0;
  });
  expect(keys).toEqual(sorted);
  expect(diags[0].path).toBe("a.js");
  for (const d of diags) {
    expect(Object.keys(d).sort()).toEqual(["col", "id", "line", "message", "path", "severity"]);
  }
});

test("FL100 flags innerHTML, insertAdjacentHTML, and document.write", () => {
  const diags = lint({
    "main.js": [
      "el.innerHTML = html;",
      "node.insertAdjacentHTML('beforeend', html);",
      "document.write(html);",
      "document",
      "  .write(more);",
    ].join("\n"),
  });
  const hits = ofId(diags, "FL100");
  expect(hits).toHaveLength(4);
  expect(hits.every((d) => d.severity === "error" && d.path === "main.js")).toBe(true);
  expect(hits[0]).toMatchObject({ line: 1, col: 4, message: "innerHTML is not allowed" });
});

test("FL100 ignores sinks in strings and comments", () => {
  const diags = lint({
    "main.js": [
      "const label = 'innerHTML';",
      "const fn = \"insertAdjacentHTML\";",
      "const w = `document.write`;",
      "// el.innerHTML = 1",
      "/* document.write(1); insertAdjacentHTML */",
      "el.textContent = label;",
    ].join("\n"),
  });
  expect(ofId(diags, "FL100")).toHaveLength(0);
});

test("FL101 flags eval( and new Function(", () => {
  const diags = lint({
    "main.js": "const a = eval(code);\nconst b = new Function('x', 'return x');\nconst c = `${eval(1)}`;\n",
  });
  const hits = ofId(diags, "FL101");
  expect(hits.map((d) => d.message)).toEqual([
    "eval() is not allowed",
    "new Function() is not allowed",
    "eval() is not allowed",
  ]);
  expect(hits.every((d) => d.severity === "error")).toBe(true);
  expect(hits[0].col).toBe(11);
});

test("FL101 ignores evaluate, comments, and template text", () => {
  const diags = lint({
    "main.js": [
      "evaluate(1);",
      "const name = 'Function';",
      "// eval(1)",
      "/* new Function('x') */",
      "const s = `eval(1) and new Function(`;",
      "function start() { return 1; }",
    ].join("\n"),
  });
  expect(ofId(diags, "FL101")).toHaveLength(0);
});

test("FL104 flags inline scripts and scripts without type=module", () => {
  const diags = lint({
    "index.html": [
      "<script>bad()</script>",
      "<script src=\"./lib.js\"></script>",
      "<script type=\"module\">stillInline()</script>",
      "<script type=\"text/javascript\" src=\"./lib.js\"></script>",
    ].join("\n"),
  });
  const hits = ofId(diags, "FL104");
  expect(hits).toHaveLength(4);
  expect(hits.every((d) => d.severity === "error")).toBe(true);
  expect(hits[0].message).toContain("inline script without src");
  expect(hits[0].message).toContain("type=module");
  expect(hits[1].message).toBe("script without type=module");
  expect(hits[2].message).toBe("inline script without src");
});

test("FL104 allows an external module script", () => {
  const diags = lint({
    "index.html": [
      "<!doctype html>",
      "<script type=\"module\" src=\"./main.js\"></script>",
      "<script",
      "  type='module'",
      "  src=\"./extra.js\"></script>",
      "<!-- <script>nope()</script> -->",
    ].join("\n"),
  });
  expect(ofId(diags, "FL104")).toHaveLength(0);
});

test("FL106 flags a style attribute", () => {
  const diags = lint({
    "index.html": "<div class=\"card\" style=\"color:red\">Hi</div>\n",
  });
  const hits = ofId(diags, "FL106");
  expect(hits).toEqual([
    {
      id: "FL106",
      severity: "error",
      path: "index.html",
      line: 1,
      col: 19,
      message: "style attribute is not allowed",
    },
  ]);
});

test("FL106 ignores classes, the style tag, and commented markup", () => {
  const diags = lint({
    "index.html": [
      "<link rel=\"stylesheet\" href=\"./app.css\">",
      "<style>.card { color: var(--bb-label); }</style>",
      "<div class=\"style\">ok</div>",
      "<!-- <div style=\"color:red\"></div> -->",
    ].join("\n"),
  });
  expect(ofId(diags, "FL106")).toHaveLength(0);
});

test("FL610 reports hex and rgb colors, warning on var(--bb- lines", () => {
  const diags = lint({
    "app.css": [
      ".title { color: #fff; background: rgb(0, 0, 0); }",
      ".soft { color: var(--bb-label, #abc); }",
      ".wide { border-color: #ccddee; }",
      "/* prefer var(--bb-label) over #fff and rgb(0, 0, 0) */",
      "#app { color: var(--bb-label); }",
    ].join("\n"),
  });
  const hits = ofId(diags, "FL610");
  expect(hits.map((d) => [d.line, d.severity, d.col])).toEqual([
    [1, "error", 17],
    [1, "error", 35],
    [2, "warn", 32],
    [3, "error", 23],
  ]);
});

test("FL610 allows token colors without literals", () => {
  const diags = lint({
    "app.css": [
      "#app {",
      "  color: var(--bb-label);",
      "  background: var(--bb-bg);",
      "  border: 1px solid var(--bb-separator);",
      "}",
    ].join("\n"),
  });
  expect(ofId(diags, "FL610")).toHaveLength(0);
});

test("FL701 flags invalid JSON and missing required fields", () => {
  const broken = lint({ "manifest.json": "{ not json" });
  expect(ofId(broken, "FL701")).toEqual([
    {
      id: "FL701",
      severity: "error",
      path: "manifest.json",
      line: 1,
      col: 1,
      message: "manifest.json is not valid JSON",
    },
  ]);

  const missing = lint({
    "manifest.json": JSON.stringify({ barebone: 1, id: "notes" }),
  });
  const hits = ofId(missing, "FL701");
  expect(hits.map((d) => d.message)).toEqual([
    "manifest.json missing name",
    "manifest.json missing start_url",
  ]);
  expect(hits.every((d) => d.severity === "error")).toBe(true);
});

test("FL701 accepts a manifest with barebone, id, name, and start_url", () => {
  const diags = lint({
    "manifest.json": JSON.stringify({
      barebone: 1,
      id: "notes",
      name: "Notes",
      start_url: "./index.html",
    }),
  });
  expect(ofId(diags, "FL701")).toHaveLength(0);
});

test("FL702 flags capability ids absent from the catalog", () => {
  const diags = lint(
    {
      "manifest.json": JSON.stringify({
        barebone: 1,
        id: "notes",
        name: "Notes",
        start_url: "./index.html",
        capabilities: [
          { id: "alarms", reason: "Schedule reminders" },
          { id: "camera", reason: "Take a photo" },
        ],
      }),
    },
    { catalog },
  );
  const hits = ofId(diags, "FL702");
  expect(hits).toHaveLength(1);
  expect(hits[0].severity).toBe("error");
  expect(hits[0].message).toBe('unknown capability "camera"');
});

test("FL702 is silent without a catalog and for known ids", () => {
  const body = JSON.stringify({
    barebone: 1,
    id: "notes",
    name: "Notes",
    start_url: "./index.html",
    capabilities: [{ id: "camera", reason: "Take a photo" }],
  });
  expect(ofId(lint({ "manifest.json": body }), "FL702")).toHaveLength(0);

  const known = lint(
    {
      "manifest.json": JSON.stringify({
        barebone: 1,
        id: "notes",
        name: "Notes",
        start_url: "./index.html",
        capabilities: ["alarms", { id: "notifications.post", reason: "Ping" }],
      }),
    },
    { catalog },
  );
  expect(ofId(known, "FL702")).toHaveLength(0);
});

test("FL003 flags paths that contain .. or _barebone/", () => {
  const diags = lint({
    "ok.js": [
      "import x from '../secret.js';",
      "import '/_barebone/v1/dom.js';",
      "export { a } from './lib.js';",
      "const dyn = import('./../other.js');",
    ].join("\n"),
    "_barebone/hack.js": "export const n = 1;\n",
    "index.html": "<script type=\"module\" src=\"../main.js\"></script>\n<a href=\"/_barebone/v1/x.html\">x</a>\n",
    "app.css": "@import \"../reset.css\";\n.bg { background: url(\"./_barebone/x.png\"); }\n",
    "manifest.json": JSON.stringify({
      barebone: 1,
      id: "notes",
      name: "Notes",
      start_url: "../index.html",
    }),
  });
  const hits = ofId(diags, "FL003");
  const where = hits.map((d) => `${d.path}:${d.line}`);
  expect(where).toEqual([
    "_barebone/hack.js:1",
    "app.css:1",
    "app.css:2",
    "index.html:1",
    "index.html:2",
    "manifest.json:1",
    "ok.js:1",
    "ok.js:4",
  ]);
  expect(hits.every((d) => d.severity === "error")).toBe(true);
});

test("FL003 reserves only _barebone/: _fl/ is an ordinary folder", () => {
  const diags = lint({
    "ok.js": "import x from './_fl/x.js';\n",
    "_fl/x.js": "export const n = 1;\n",
  });
  expect(ofId(diags, "FL003")).toHaveLength(0);
  const bg = lint({ "manifest.json": bgManifest({ module: "/_fl/bg.js", triggers: ["sms"] }) });
  expect(ofId(bg, "FL713")).toHaveLength(0);
});

test("FL701 wants the barebone key; the old fl key does not count", () => {
  const diags = lint({ "manifest.json": JSON.stringify({ fl: 1, id: "notes", name: "Notes", start_url: "./index.html" }) });
  expect(ofId(diags, "FL701").some((d) => d.message.includes("barebone"))).toBe(true);
});

test("FL003 allows relative files that stay inside the app", () => {
  const diags = lint({
    "main.js": "import { start } from './lib.js';\nstart();\n",
    "lib.js": "export function start() {}\n",
    "index.html": "<script type=\"module\" src=\"./main.js\"></script>\n<link rel=\"stylesheet\" href=\"./app.css\">\n",
    "app.css": "@import \"./extra.css\";\n.bg { background: url(\"./icon.png\"); }\n",
    "extra.css": ".bg { color: var(--bb-label); }\n",
    "manifest.json": JSON.stringify({
      barebone: 1,
      id: "notes",
      name: "Notes",
      start_url: "./index.html",
    }),
  });
  expect(ofId(diags, "FL003")).toHaveLength(0);
});

test("FL009 flags a suppression that has no reason", () => {
  const diags = lint({
    "main.js": "// bb-allow FL402\nconst view = html`<ul>${items.map((item) => html`<li>${item}</li>`)}</ul>`;\n",
    "app.css": "/* bb-allow FL611 */\nh1 { font-family: system-ui, sans-serif; }\n",
  });
  const hits = ofId(diags, "FL009");
  expect(hits.map((d) => [d.path, d.line, d.severity])).toEqual([
    ["app.css", 1, "warn"],
    ["main.js", 1, "warn"],
  ]);
  expect(ofId(diags, "FL402")).toHaveLength(1);
  expect(ofId(diags, "FL611")).toHaveLength(1);

  const locked = lint({ "main.js": "// bb-allow FL100: not allowed\nel.innerHTML = 1;\n" });
  expect(ofId(locked, "FL100")).toHaveLength(1);
  expect(ofId(locked, "FL009")).toHaveLength(0);
});

test("FL402 warns when an unkeyed template map is passed into a list", () => {
  const bad = lint({
    "main.js": "const view = html`<ul>${items.map((item) => html`<li>${item.name}</li>`)}</ul>`;\n",
  });
  const hits = ofId(bad, "FL402");
  expect(hits).toHaveLength(1);
  expect(hits[0].severity).toBe("warn");
  expect(hits[0].message).toContain("repeat(items, key, tpl)");

  const good = lint({
    "main.js": "const view = html`<ul>${repeat(items, (item) => item.id, (item) => html`<li>${item.name}</li>`)}</ul>`;\nconst names = items.map((item) => item.name);\n",
  });
  expect(ofId(good, "FL402")).toHaveLength(0);

  const allowed = lint({
    "main.js": "// bb-allow FL402: static menu\nconst view = html`<ul>${items.map((item) => html`<li>${item.name}</li>`)}</ul>`;\n",
  });
  expect(ofId(allowed, "FL402")).toHaveLength(0);
  expect(ofId(allowed, "FL009")).toHaveLength(0);
});

test("FL302 reports an unknown bb-btn modifier", () => {
  const diags = lint({
    "index.html": "<button class=\"bb-btn bb-btn-primary bb-btn-blue\">Go</button>\n",
    "main.js": "el.classList.add('bb-btn-huge');\n",
  });
  const hits = ofId(diags, "FL302");
  expect(hits.map((d) => [d.path, d.severity, d.message])).toEqual([
    ["index.html", "info", 'unknown bb-btn modifier "bb-btn-blue"'],
    ["main.js", "info", 'unknown bb-btn modifier "bb-btn-huge"'],
  ]);

  const known = lint({
    "index.html": "<button class=\"bb-btn bb-btn-primary bb-btn-sm bb-btn-outline\">Go</button>\n",
  });
  expect(ofId(known, "FL302")).toHaveLength(0);
});

test("FL611 warns on a font-family literal", () => {
  const diags = lint({
    "app.css": [
      "body { font-family: system-ui, sans-serif; }",
      "code { font-family: var(--bb-font-mono); }",
      "h1 {",
      "  /* bb-allow FL611: matches the host */",
      "  font-family: Georgia, serif;",
      "}",
    ].join("\n"),
  });
  const hits = ofId(diags, "FL611");
  expect(hits).toEqual([
    {
      id: "FL611",
      severity: "warn",
      path: "app.css",
      line: 1,
      col: 8,
      message: "font-family literal; use var(--bb-font-ui)",
    },
  ]);
});

test("FL612 notes a px font-size", () => {
  const diags = lint({
    "app.css": "p { font-size: 16px; }\nh1 { font-size: var(--bb-text-xl); }\nsmall { font-size: 0.85rem; }\n",
  });
  const hits = ofId(diags, "FL612");
  expect(hits).toHaveLength(1);
  expect(hits[0].severity).toBe("info");
  expect(hits[0].line).toBe(1);
  expect(hits[0].message).toContain("px font size");
});

test("FL613 warns on a border-radius literal", () => {
  const diags = lint({
    "app.css": ".card { border-radius: 12px; }\n.btn { border-radius: var(--bb-radius-field); }\n",
  });
  const hits = ofId(diags, "FL613");
  expect(hits).toHaveLength(1);
  expect(hits[0]).toMatchObject({
    severity: "warn",
    line: 1,
    message: "border-radius literal; use var(--bb-radius-*)",
  });
});

test("FL614 warns when an app redefines an --bb-* token", () => {
  const diags = lint({
    "app.css": ":root { --bb-accent: var(--bb-accent); --note: var(--bb-accent); }\n",
  });
  const hits = ofId(diags, "FL614");
  expect(hits).toHaveLength(1);
  expect(hits[0].severity).toBe("warn");
  expect(hits[0].message).toContain("private token");
});

test("FL615 warns on outline none without a focus-visible style", () => {
  const bad = lint({ "app.css": "button { outline: none; }\n" });
  expect(ofId(bad, "FL615")).toHaveLength(1);
  expect(ofId(bad, "FL615")[0].severity).toBe("warn");

  const good = lint({
    "app.css": "button:focus-visible { outline: 2px solid var(--bb-accent); }\nbutton { outline: none; }\n",
  });
  expect(ofId(good, "FL615")).toHaveLength(0);
});

test("FL721 errors when a role and its content fail 4.5:1", () => {
  const bad = {
    modes: ["light"],
    light: { primary: "#ffffff", "primary-content": "#f4f4f4" },
  };
  const diags = lint(
    { "palette.json": JSON.stringify(bad, null, 2) },
    { profile: "theme" },
  );
  const hits = ofId(diags, "FL721");
  expect(hits).toHaveLength(1);
  expect(hits[0].severity).toBe("error");
  expect(hits[0].message).toContain("primary / primary-content");
  expect(hits[0].message).toContain("< 4.5");

  const good = {
    modes: ["light"],
    light: { primary: "#1a1b26", "primary-content": "#ffffff" },
  };
  expect(ofId(lint({ "palette.json": JSON.stringify(good) }, { profile: "theme" }), "FL721")).toHaveLength(0);
});

test("a small valid app produces no diagnostics", () => {
  const diags = lint(
    {
      "manifest.json": JSON.stringify({
        barebone: 1,
        id: "notes",
        name: "Notes",
        version: "1.0.0",
        profile: "myapp",
        start_url: "./index.html",
        capabilities: [{ id: "alarms", reason: "Schedule reminders" }],
      }),
      "index.html": "<script type=\"module\" src=\"./main.js\"></script>\n<div class=\"app\"></div>\n",
      "main.js": "// Notes screen.\ndocument.body.textContent = 'ok';\n",
      "app.css": "/* Notes screen. */\n@layer bb.components {\n  .app { color: var(--bb-label); }\n}\n",
    },
    { catalog },
  );
  expect(diags).toEqual([]);
});

test("FL001 flags a bare or remote import specifier", () => {
  const diags = lint({ "main.js": "import 'left-pad';\n" });
  const hits = ofId(diags, "FL001");
  expect(hits).toHaveLength(1);
  expect(hits[0]).toMatchObject({ severity: "error", message: "bare or remote import specifier" });
});

test("FL001 allows an https import and a fetch to any https origin", () => {
  const diags = lint({
    "main.js": [
      "// Feed.",
      "import * as three from 'https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.module.min.js';",
      "const left = await import('https://esm.sh/left-pad@1.3.0');",
      "const feed = await fetch('https://api.example.org/feed');",
      "export { three, left, feed };",
      "",
    ].join("\n"),
  });
  expect(diags.filter((d) => d.severity === "error")).toEqual([]);
  expect(ofId(diags, "FL001")).toEqual([]);
});

test("FL001 rejects an http or protocol-relative import", () => {
  const diags = lint({ "main.js": "// Feed.\nimport 'http://cdn.example.com/x.js';\nimport '//cdn.example.com/y.js';\n" });
  expect(ofId(diags, "FL001").map((d) => d.message)).toEqual(["remote import must be https", "remote import must be https"]);
});

test("FL002 flags a relative import without .js", () => {
  const diags = lint({ "main.js": "import x from './util';\n" });
  expect(ofId(diags, "FL002")[0]).toMatchObject({ severity: "error", message: "relative import without .js" });
});

test("FL005 flags an unknown /_barebone/v1/ module", () => {
  const diags = lint({ "main.js": "import '/_barebone/v1/missing.js';\n" });
  expect(ofId(diags, "FL005")[0]).toMatchObject({
    severity: "error",
    message: 'unknown /_barebone/v1/ module "missing.js"',
  });
});

test("FL005 accepts the apps.test API module in a test file", () => {
  const diags = lint({ "packet.test.js": "import { test, assert } from '/_barebone/v1/test.js';\ntest('x', () => assert(true));\n" });
  expect(ofId(diags, "FL005")).toHaveLength(0);
});

test("FL007 flags import() with a non-literal specifier", () => {
  const diags = lint({ "main.js": "const mod = import(name);\n" });
  expect(ofId(diags, "FL007")[0]).toMatchObject({
    severity: "error",
    message: "import() specifier must be a string literal",
  });
});

test("FL102 flags an on* attribute", () => {
  const diags = lint({ "index.html": "<button onclick=\"go()\">Go</button>\n" });
  expect(ofId(diags, "FL102")[0]).toMatchObject({ severity: "error", message: "onclick attribute is not allowed" });
});

test("FL103 flags inline script and style", () => {
  const diags = lint({ "index.html": "<style>.a{}</style>\n<script>bad()</script>\n" });
  const hits = ofId(diags, "FL103");
  expect(hits.map((d) => d.message)).toEqual([
    "inline style; use ./app.css",
    "inline script; use ./main.js",
  ]);
  expect(hits.every((d) => d.severity === "error")).toBe(true);
});

test("FL105 flags alert, confirm, and prompt", () => {
  const diags = lint({ "main.js": "alert(1);\nconfirm(1);\nprompt(1);\n" });
  expect(ofId(diags, "FL105").map((d) => d.message)).toEqual([
    "alert() is not allowed; use bb.confirm, bb.prompt or dialog() from /_barebone/v1/app.js",
    "confirm() is not allowed; use bb.confirm, bb.prompt or dialog() from /_barebone/v1/app.js",
    "prompt() is not allowed; use bb.confirm, bb.prompt or dialog() from /_barebone/v1/app.js",
  ]);
});

test("FL105 allows confirm and prompt imported from the runtime, still flags alert", () => {
  const src = "import { confirm, prompt as ask } from '/_barebone/v1/app.js';\nawait confirm('x');\nawait ask('y');\nprompt('z');\nalert(1);\n";
  const hits = ofId(lint({ "main.js": src }), "FL105").map((d) => d.message.split("(")[0]);
  expect(hits).toEqual(["prompt", "alert"]);
  expect(ofId(lint({ "main.js": "import { confirm } from '/_barebone/v1/index.js';\nconfirm('x');\n" }), "FL105")).toHaveLength(0);
});

test("FL107 flags a javascript: URL", () => {
  const diags = lint({ "index.html": "<a href=\"javascript:void(0)\">x</a>\n" });
  expect(ofId(diags, "FL107")[0]).toMatchObject({ severity: "error", message: "javascript: URL" });
});

test("FL108 flags iframe and meta http-equiv", () => {
  const diags = lint({ "index.html": "<iframe src=\"x\"></iframe>\n<meta http-equiv=\"refresh\" content=\"0\">\n" });
  expect(ofId(diags, "FL108").map((d) => d.message)).toEqual([
    "<iframe> is not supported",
    "meta http-equiv is not supported",
  ]);
});

test("FL109 flags SharedWorker and allows service worker registration", () => {
  expect(ofId(lint({ "main.js": "new SharedWorker('./w.js');\n" }), "FL109")[0].severity).toBe("error");
  expect(ofId(lint({ "main.js": "navigator.serviceWorker.register('./sw.js');\n" }), "FL109")).toHaveLength(0);
});

test("FL110 flags window.open", () => {
  const diags = lint({ "main.js": "window.open('/next');\n" });
  expect(ofId(diags, "FL110")[0]).toMatchObject({ severity: "error", message: "window.open is not allowed" });
});

test("FL113 flags access to __barebone host internals", () => {
  const diags = lint({ "main.js": "window.__barebonePort = true;\n" });
  expect(ofId(diags, "FL113")[0]).toMatchObject({ severity: "error", message: "access to host internal __barebone*" });
});

test("FL114 flags script inside SVG", () => {
  const diags = lint({ "icon.svg": "<svg xmlns=\"http://www.w3.org/2000/svg\"><script></script></svg>\n" });
  expect(ofId(diags, "FL114")[0]).toMatchObject({ severity: "error", message: "SVG contains script" });
});

test("FL200 warns on direct barebone", () => {
  const diags = lint({ "main.js": "window.barebone.invoke('alarms.list');\n" });
  expect(ofId(diags, "FL200")[0]).toMatchObject({
    severity: "warn",
    message: "direct barebone; use call() from bridge.js",
  });
});

test("FL201 flags an unknown bridge method", () => {
  const diags = lint(
    { "main.js": "barebone.invoke('nope.thing');\n" },
    { catalog: { capabilities: { alarms: { methods: ["alarms.list"], events: [] } } } },
  );
  expect(ofId(diags, "FL201")[0]).toMatchObject({
    severity: "error",
    message: 'unknown bridge method "nope.thing"',
  });
});

test("FL202 needs no capability for net.fetch", () => {
  const catalog = { capabilities: { "net.user": { methods: ["net.fetch"], events: [] } } };
  const diags = lint(
    {
      "manifest.json": JSON.stringify({
        barebone: 1, id: "feed", name: "Feed", version: "1.0.0", start_url: "./index.html", capabilities: [],
      }),
      "main.js": "barebone.invoke('net.fetch', { url: 'https://example.com/feed' });\n",
    },
    { catalog },
  );
  expect(ofId(diags, "FL202")).toEqual([]);
});

test("FL202 flags a capability that is used but not declared", () => {
  const diags = lint(
    {
      "manifest.json": JSON.stringify({
        barebone: 1, id: "notes", name: "Notes", version: "1.0.0", start_url: "./index.html", capabilities: [],
      }),
      "main.js": "barebone.invoke('alarms.list');\n",
    },
    { catalog: { capabilities: { alarms: { methods: ["alarms.list"], events: [] } } } },
  );
  expect(ofId(diags, "FL202")[0]).toMatchObject({
    severity: "error",
    message: "capability alarms is used but not declared",
  });
});

test("FL203 warns when a declared capability is unused", () => {
  const diags = lint(
    {
      "manifest.json": JSON.stringify({
        barebone: 1, id: "notes", name: "Notes", version: "1.0.0", start_url: "./index.html",
        capabilities: [{ id: "alarms", reason: "Schedule reminders" }],
      }),
      "main.js": "// notes\n",
    },
    { catalog: { capabilities: { alarms: { methods: ["alarms.list"], events: ["alarms.fired"] } } } },
  );
  expect(ofId(diags, "FL203")[0]).toMatchObject({
    severity: "warn",
    message: "capability alarms is declared but unused",
  });
});

test("FL207 flags a non-literal call() method name", () => {
  const diags = lint({ "main.js": "barebone.invoke(name);\n" });
  expect(ofId(diags, "FL207")[0]).toMatchObject({
    severity: "error",
    message: "call() method name must be a literal",
  });
});

test("FL300 warns when getElementById names a missing id", () => {
  const diags = lint({
    "index.html": "<div id=\"ok\"></div>\n",
    "main.js": "document.getElementById('missing');\n",
  });
  expect(ofId(diags, "FL300")[0]).toMatchObject({ severity: "warn", message: 'id "missing" is not in the HTML' });
});

test("FL301 flags a duplicate static id", () => {
  const diags = lint({ "index.html": "<div id=\"a\"></div><span id=\"a\"></span>\n" });
  expect(ofId(diags, "FL301")[0]).toMatchObject({ severity: "error", message: 'duplicate id "a"' });
});

test("FL303 warns when a script is not reachable from index.html", () => {
  const diags = lint({
    "index.html": "<!doctype html><html><script type=\"module\" src=\"./main.js\"></script></html>\n",
    "main.js": "// app\n",
    "orphan.js": "// leftover\n",
  });
  const hits = ofId(diags, "FL303");
  expect(hits.map((d) => d.path)).toEqual(["orphan.js"]);
  expect(hits[0].severity).toBe("warn");
});

test("FL303 skips *.test.js files, but still reports a module only a test imports", () => {
  const diags = lint({
    "index.html": "<!doctype html><html><script type=\"module\" src=\"./main.js\"></script></html>\n",
    "main.js": "// app\n",
    "app.test.js": "import { helper } from './helper.js';\n// test\n",
    "helper.js": "// only the test uses this\nexport const helper = 1;\n",
  });
  expect(ofId(diags, "FL303").map((d) => d.path)).toEqual(["helper.js"]);
});

test("FL400 warns on an async forEach callback", () => {
  const diags = lint({ "main.js": "items.forEach(async (item) => {});\n" });
  expect(ofId(diags, "FL400")[0]).toMatchObject({
    severity: "warn",
    message: "async callback in forEach; use for...of + await",
  });
});

test("FL403 warns on raw localStorage and JSON.parse outside try", () => {
  const diags = lint({ "main.js": "localStorage.setItem('a', '1');\nconst data = JSON.parse(text);\n" });
  expect(ofId(diags, "FL403").map((d) => d.message)).toEqual([
    "raw localStorage; use store()",
    "JSON.parse outside try; use store()",
  ]);
});

test("FL500 warns on var", () => {
  const diags = lint({ "main.js": "var count = 1;\n" });
  expect(ofId(diags, "FL500")[0]).toMatchObject({ severity: "warn", message: "var; use let or const" });
});

test("FL501 warns on == and !=", () => {
  const diags = lint({ "main.js": "if (a == b && c != d) {}\n" });
  expect(ofId(diags, "FL501").map((d) => d.message)).toEqual(["== ; use ===", "!= ; use !=="]);
  expect(ofId(lint({ "main.js": "if (a === b && c !== d) {}\n" }), "FL501")).toHaveLength(0);
});

test("FL502 warns when main.js is longer than 80 lines", () => {
  const diags = lint({ "main.js": "// app\n" + "const x = 1;\n".repeat(81) });
  expect(ofId(diags, "FL502")[0]).toMatchObject({ severity: "warn", message: "main.js is longer than 80 lines" });
});

test("FL503 warns when a file has no header comment", () => {
  const diags = lint({ "main.js": "const ready = true;\n" });
  expect(ofId(diags, "FL503")[0]).toMatchObject({ severity: "warn", message: "missing header comment" });
});

test("FL504 notes a leftover console.log", () => {
  const diags = lint({ "main.js": "console.log(1);\n" });
  expect(ofId(diags, "FL504")[0]).toMatchObject({ severity: "info", message: "leftover console.log" });
});

test("FL505 errors on a name that is read or written but never declared", () => {
  const diags = lint({
    "main.js": "import { a } from './x.js';\nfoo(a);\nbar = 1;\nfoo(a);\n",
  });
  expect(ofId(diags, "FL505").map((d) => [d.line, d.col, d.severity, d.message])).toEqual([
    [2, 1, "error", '"foo" is not defined (not declared, imported or a browser global)'],
    [3, 1, "error", '"bar" is not defined (not declared, imported or a browser global)'],
  ]);
});

test("FL505 accepts declared, imported, browser and Barebone globals, and typeof probes", () => {
  const diags = lint({
    "main.js": [
      "import { a } from './x.js';",
      "const local = 1;",
      "function f(p) { return [a, local, p, window, document, Math, Promise]; }",
      "if (typeof maybeMissing === 'undefined') {}",
      "barebone.invoke('x', {}); bb.toast('hi'); bareboneTool.run(); __bareboneInternal();",
      "",
    ].join("\n"),
  });
  expect(ofId(diags, "FL505")).toHaveLength(0);
});

test("FL505 is an error that bb-allow does not waive (same as FL100)", () => {
  const diags = lint({ "main.js": "// bb-allow FL505: intentional\nmissingThing();\n" });
  expect(ofId(diags, "FL505")).toHaveLength(1);
});

test("FL506 warns on an imported binding that is never used", () => {
  const diags = lint({
    "main.js": "import { used, unused } from './x.js';\nimport * as ns from './y.js';\nconsole.log(used);\n",
  });
  expect(ofId(diags, "FL506").map((d) => [d.line, d.severity, d.message])).toEqual([
    [1, "warn", '"unused" is imported but never used'],
    [2, "warn", '"ns" is imported but never used'],
  ]);
  expect(ofId(lint({ "main.js": "import { a } from './x.js';\nexport { a };\n" }), "FL506")).toHaveLength(0);
});

test("FL507 warns on an empty catch block but not one with a comment", () => {
  expect(ofId(lint({ "main.js": "try { go(); } catch (e) {}\n" }), "FL507")[0]).toMatchObject({
    severity: "warn",
    line: 1,
  });
  expect(ofId(lint({ "main.js": "try { go(); } catch (e) { /* offline is fine */ }\n" }), "FL507")).toHaveLength(0);
  expect(ofId(lint({ "main.js": "try { go(); } catch (e) { report(e); }\n" }), "FL507")).toHaveLength(0);
});

test("FL508 names the template literal that lost its closing backtick", () => {
  const src = [
    "render(a, () => html`${repeat(list, (d) => d.id, (d) => html`",
    "  <p>${d.name}</p>",
    "`)});",
    "function b() {",
    "  render(c, () => html`",
    '    <div class="x">${1}</div>',
    "  `);",
    "}",
  ].join("\n");
  const [d] = ofId(lint({ "main.js": src }), "FL508");
  expect(d.line).toBe(6);
  expect(d.message).toMatch(/starts on line 1 .* backtick on line 5/);
  // A plain error after a whole template keeps the plain message.
  const [plain] = ofId(lint({ "main.js": "const a = `x\ny`;\nconst = 1;" }), "FL508");
  expect(plain.message).not.toMatch(/backtick/);
  const [end] = ofId(lint({ "main.js": "const a = 1;\nconst b = `x\ny;" }), "FL508");
  expect(end.message).toMatch(/starts on line 2 is never closed/);
});

test("FL508 reports a JavaScript syntax error once and skips the scope rules", () => {
  const diags = lint({ "main.js": "const q = ;\nfoo();\nimport { x } from './x.js';\n" });
  expect(ofId(diags, "FL508").map((d) => [d.line, d.col, d.severity])).toEqual([[1, 11, "error"]]);
  expect(ofId(diags, "FL508")[0].message).toMatch(/^JavaScript syntax error: /);
  expect(ofId(diags, "FL505")).toHaveLength(0);
  expect(ofId(diags, "FL506")).toHaveLength(0);
});

test("FL509 errors on a CSS stylesheet that does not parse", () => {
  const broken = lint({ "app.css": "/* app */\n.a { color: red;\n" });
  expect(ofId(broken, "FL509")[0]).toMatchObject({ severity: "error", line: 2, col: 1 });
  expect(ofId(broken, "FL509")[0].message).toMatch(/^CSS syntax error: /);
  expect(ofId(lint({ "app.css": "/* app */\n@layer bb.components { .a { color: red; } }\n" }), "FL509")).toHaveLength(0);
});

test("FL510 warns on an end tag with no open element, but not on void or matched tags", () => {
  const diags = lint({
    "index.html": "<!doctype html>\n<div><img src=a.png><p>text</p></span></div>\n<br></br>\n",
  });
  expect(ofId(diags, "FL510").map((d) => [d.line, d.col, d.severity, d.message])).toEqual([
    [2, 32, "warn", "end tag </span> has no matching open element"],
    [3, 5, "warn", "end tag </br> has no matching open element"],
  ]);
});

test("FL600 flags a viewport without viewport-fit=cover", () => {
  const diags = lint({ "index.html": "<!doctype html><html><meta name=\"viewport\" content=\"width=device-width\"></html>\n" });
  expect(ofId(diags, "FL600")[0]).toMatchObject({
    severity: "error",
    message: "viewport meta missing viewport-fit=cover",
  });
});

test("FL601 flags a viewport that disables zoom", () => {
  const diags = lint({
    "index.html": "<!doctype html><html><meta name=\"viewport\" content=\"width=device-width, viewport-fit=cover, user-scalable=no\"></html>\n",
  });
  expect(ofId(diags, "FL601")[0]).toMatchObject({ severity: "error", message: "viewport disables zoom" });
  expect(ofId(diags, "FL600")).toHaveLength(0);
});

test("FL602 flags a document without the module entry script", () => {
  const diags = lint({
    "index.html": "<!doctype html><html><meta name=\"viewport\" content=\"width=device-width, viewport-fit=cover\"></html>\n",
  });
  expect(ofId(diags, "FL602")[0]).toMatchObject({
    severity: "error",
    message: 'missing <script type="module" src="./main.js">',
  });
});

test("FL603 flags app CSS that comes before base.css and theme.css", () => {
  const diags = lint({
    "index.html": [
      "<!doctype html><html><head>",
      "<meta name=\"viewport\" content=\"width=device-width, viewport-fit=cover\">",
      "<link rel=\"stylesheet\" href=\"./app.css\">",
      "<link rel=\"stylesheet\" href=\"/_barebone/v1/base.css\">",
      "<link rel=\"stylesheet\" href=\"/_barebone/v1/theme.css\">",
      "<script type=\"module\" src=\"./main.js\"></script>",
      "</head></html>",
    ].join(""),
  });
  expect(ofId(diags, "FL603")[0]).toMatchObject({
    severity: "error",
    message: "base.css, tokens.css, components.css and theme.css must come before app CSS",
  });
});

test("FL604 flags @import", () => {
  const diags = lint({
    "app.css": "/* screen */\n@import \"./x.css\";\n.a { background: url(https://cdn.example/a.png); }\n",
  });
  expect(ofId(diags, "FL604").map((d) => d.message)).toEqual(["@import is not allowed"]);
});

test("FL605 warns on fixed positioning without a safe-area inset", () => {
  const diags = lint({ "app.css": "/* screen */\n.bar { position: fixed; top: 0; }\n" });
  expect(ofId(diags, "FL605")[0]).toMatchObject({
    severity: "warn",
    message: "fixed or sticky position without a safe-area inset",
  });
});

test("FL606 warns on !important", () => {
  const diags = lint({ "app.css": "/* screen */\n.a { color: var(--bb-label) !important; }\n" });
  expect(ofId(diags, "FL606")[0]).toMatchObject({ severity: "warn", message: "!important" });
});

test("FL607 warns on 100vh", () => {
  const diags = lint({ "app.css": "/* screen */\n.a { height: 100vh; }\n" });
  expect(ofId(diags, "FL607")[0]).toMatchObject({ severity: "warn", message: "100vh; use 100dvh" });
});

test("FL608 warns on 100vw", () => {
  const diags = lint({ "app.css": "/* screen */\n.a { width: 100vw; }\n" });
  expect(ofId(diags, "FL608")[0]).toMatchObject({ severity: "warn", message: "100vw; use 100%" });
});

test("FL609 warns on a fixed width over 480px", () => {
  const bad = lint({ "app.css": "/* screen */\n.a { width: 800px; }\n" });
  expect(ofId(bad, "FL609")[0]).toMatchObject({ severity: "warn", message: "fixed width over 480px" });
  const ok = lint({ "app.css": "/* screen */\n.a { max-width: 800px; }\n" });
  expect(ofId(ok, "FL609")).toHaveLength(0);
});

test("FL620 flags an img without alt", () => {
  const diags = lint({ "index.html": "<img src=\"a.png\">\n" });
  expect(ofId(diags, "FL620")[0]).toMatchObject({ severity: "error", message: "img without alt" });
});

test("FL621 flags a button without an accessible name", () => {
  const diags = lint({ "index.html": "<button type=\"button\"></button>\n" });
  expect(ofId(diags, "FL621")[0]).toMatchObject({ severity: "error", message: "button without an accessible name" });
});

test("FL622 flags a form control without a label", () => {
  const diags = lint({ "index.html": "<input id=\"q\" type=\"search\">\n" });
  expect(ofId(diags, "FL622")[0]).toMatchObject({ severity: "error", message: "input without a label" });
});

test("FL623 warns on a click handler on a div", () => {
  const diags = lint({ "index.html": "<div onclick=\"go()\">x</div>\n" });
  expect(ofId(diags, "FL623")[0]).toMatchObject({ severity: "warn", message: "click handler on div; use button" });
});

test("FL624 warns when html has no lang", () => {
  const diags = lint({ "index.html": "<!doctype html><html><body></body></html>\n" });
  expect(ofId(diags, "FL624")[0]).toMatchObject({ severity: "warn", message: "html element missing lang" });
});

test("FL625 warns when a heading level is skipped", () => {
  const diags = lint({ "index.html": "<!doctype html><html lang=\"en\"><h1>A</h1><h3>C</h3></html>\n" });
  expect(ofId(diags, "FL625")[0]).toMatchObject({ severity: "warn", message: "skipped heading level h1 to h3" });
});

test("FL626 warns on a positive tabindex", () => {
  const diags = lint({ "index.html": "<div tabindex=\"2\"></div>\n" });
  expect(ofId(diags, "FL626")[0]).toMatchObject({ severity: "warn", message: "positive tabindex" });
});

test("FL700 flags a disallowed file type", () => {
  const diags = lint({ "payload.exe": "nope\n" });
  expect(ofId(diags, "FL700")[0]).toMatchObject({ severity: "error", message: 'disallowed file type ".exe"' });
});

test("FL703 flags a missing or non-semver version", () => {
  const missing = lint({
    "manifest.json": JSON.stringify({ barebone: 1, id: "notes", name: "Notes", start_url: "./index.html" }),
  });
  expect(ofId(missing, "FL703")[0]).toMatchObject({ severity: "error", message: "manifest.json missing version" });
  const bad = lint({
    "manifest.json": JSON.stringify({ barebone: 1, id: "notes", name: "Notes", version: "1.0", start_url: "./index.html" }),
  });
  expect(ofId(bad, "FL703")[0]).toMatchObject({ severity: "error", message: "version must be semver" });
});

test("FL708 checks launcher shortcuts", () => {
  const base = { barebone: 1, id: "notes", name: "Notes", version: "1.0.0", start_url: "./index.html" };
  const good = lint({ "manifest.json": JSON.stringify({ ...base, shortcuts: [{ id: "new", name: "New note", url: "./#new" }] }) });
  expect(ofId(good, "FL708").length).toBe(0);
  expect(ofId(good, "FL705").length).toBe(0);
  for (const url of ["https://evil.example/", "//evil.example", "./../x", "javascript:alert(1)", "/_barebone/v1/bridge.js"]) {
    const bad = lint({ "manifest.json": JSON.stringify({ ...base, shortcuts: [{ id: "x", name: "X", url }] }) });
    expect(ofId(bad, "FL708").length).toBe(1);
  }
});

test("FL705 warns on an unknown manifest field", () => {
  const diags = lint({
    "manifest.json": JSON.stringify({
      barebone: 1, id: "notes", name: "Notes", version: "1.0.0", start_url: "./index.html", extra: true,
    }),
  });
  expect(ofId(diags, "FL705")[0]).toMatchObject({ severity: "warn", message: 'unknown manifest field "extra"' });
});

test("FL708 flags a capability reason outside 10–140 characters", () => {
  const diags = lint({
    "manifest.json": JSON.stringify({
      barebone: 1, id: "notes", name: "Notes", version: "1.0.0", start_url: "./index.html",
      capabilities: [{ id: "alarms", reason: "Short" }],
    }),
  });
  expect(ofId(diags, "FL708")[0]).toMatchObject({
    severity: "error",
    message: "capability reason must be 10–140 characters",
  });
});

test("FL709 flags a file over the text size limit", () => {
  const diags = lint({ "notes.txt": "x".repeat(512 * 1024 + 1) });
  expect(ofId(diags, "FL709")[0]).toMatchObject({ severity: "error", message: "file exceeds the text size limit" });
  const raised = lint(
    { "notes.txt": "x".repeat(512 * 1024 + 1) },
    { limits: { textBytes: 600 * 1024, maxFiles: 256, packageBytes: 10 * 1024 * 1024 } },
  );
  expect(ofId(raised, "FL709")).toEqual([]);
});

test("FL720 flags a palette that is missing required keys", () => {
  const diags = lint({ "palette.json": JSON.stringify({ modes: ["light"], light: {} }) });
  expect(ofId(diags, "FL720").some((d) => d.message === "palette missing base-100")).toBe(true);
  expect(ofId(diags, "FL720").every((d) => d.severity === "error")).toBe(true);
});

test("FL722 flags code files in a theme package", () => {
  const diags = lint({ "app.css": "/* theme */\n.a { color: var(--bb-label); }\n" }, { profile: "theme" });
  expect(ofId(diags, "FL722")[0]).toMatchObject({
    severity: "error",
    message: "theme packages cannot contain code or SVG",
  });
});

// WebAssembly needs the wasm capability; a .wasm file in the app counts as a use.
const wasmManifest = (caps) =>
  JSON.stringify({
    barebone: 1, id: "wasm-app", name: "Wasm", version: "1.0.0", start_url: "./index.html",
    capabilities: caps,
  });
const WASM_CAP = [{ id: "wasm", reason: "Run the add module shipped in this app" }];

test("FL700 allows a .wasm file", () => {
  const diags = lint({ "manifest.json": wasmManifest(WASM_CAP), "add.wasm": "" });
  expect(ofId(diags, "FL700")).toEqual([]);
});

test("FL202 flags a .wasm file when wasm is not declared, and allows it when declared", () => {
  const undeclared = lint({ "manifest.json": wasmManifest([]), "add.wasm": "" });
  expect(ofId(undeclared, "FL202")[0]).toMatchObject({
    severity: "error", path: "add.wasm", message: "capability wasm is used but not declared",
  });
  const declared = lint({ "manifest.json": wasmManifest(WASM_CAP), "add.wasm": "" });
  expect(ofId(declared, "FL202")).toEqual([]);
});

test("FL202 flags WebAssembly in a script when wasm is not declared", () => {
  const src = "// Add.\nconst m = await WebAssembly.instantiate(bytes);\n";
  const undeclared = lint({ "manifest.json": wasmManifest([]), "main.js": src });
  expect(ofId(undeclared, "FL202")[0]).toMatchObject({
    severity: "error", path: "main.js", line: 2, message: "capability wasm is used but not declared",
  });
  expect(ofId(lint({ "manifest.json": wasmManifest(WASM_CAP), "main.js": src }), "FL202")).toEqual([]);
});

test("FL202 ignores WebAssembly in comments", () => {
  const diags = lint({ "manifest.json": wasmManifest([]), "main.js": "// WebAssembly is not used here.\nconst x = 1;\n" });
  expect(ofId(diags, "FL202")).toEqual([]);
});

// Manifest background {module, triggers}; needs the background capability.
const bgManifest = (background, caps = [{ id: "background", reason: "Reply to messages while the app is closed" }], extra = {}) =>
  JSON.stringify({
    barebone: 1, id: "bg", name: "Bg", version: "1.0.0", start_url: "./index.html",
    capabilities: caps, background, ...extra,
  });

test("FL713 accepts a valid background and FL705 knows the field", () => {
  const diags = lint({ "manifest.json": bgManifest({ module: "./bg.js", triggers: ["sms", "periodic:30", "notifications.action", "geofence", "sync", "notification", "screening"] }) });
  expect(ofId(diags, "FL713")).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
  expect(ofId(lint({ "manifest.json": bgManifest({ module: "/jobs/run.mjs", triggers: [] }) }), "FL713")).toHaveLength(0);
});

test("FL713 rejects bad background modules", () => {
  const bad = ["bg.js", "../bg.js", "./../bg.js", "//cdn.example.com/bg.js", "https://x.example.com/bg.js",
    "/_barebone/v1/bg.js", "./_BAREBONE/x.js", "/bg.ts", "/bg.js?x=1", "/bg.js#a", "/b g.js", "./a//b.js", "/<x>.js", "", 7];
  for (const module of bad) {
    const diags = lint({ "manifest.json": bgManifest({ module, triggers: ["sms"] }) });
    expect(ofId(diags, "FL713").length).toBe(1);
  }
});

test("FL713 rejects bad triggers and periodic under 15 minutes", () => {
  for (const trigger of ["periodic:14", "periodic:", "periodic", "periodic:10081", "manual", "SMS", 3]) {
    const diags = lint({ "manifest.json": bgManifest({ module: "./bg.js", triggers: [trigger] }) });
    expect(ofId(diags, "FL713").length).toBe(1);
  }
  expect(ofId(lint({ "manifest.json": bgManifest({ module: "./bg.js", triggers: ["periodic:15", "periodic:60"] }) }), "FL713").length).toBe(1);
  expect(ofId(lint({ "manifest.json": bgManifest({ module: "./bg.js" }) }), "FL713").length).toBe(1);
  expect(ofId(lint({ "manifest.json": bgManifest("./bg.js") }), "FL713").length).toBe(1);
});

test("FL713 requires the background capability", () => {
  const diags = lint({ "manifest.json": bgManifest({ module: "./bg.js", triggers: ["sms"] }, []) });
  expect(ofId(diags, "FL713").map((d) => d.message)).toEqual(["background needs the background capability"]);
});

// Manifest handles {mimeTypes?, schemes?, links?}; mimeTypes need share.receive.
const handlesManifest = (handles, caps = [{ id: "share.receive", reason: "Open pictures other apps send here" }], extra = {}) =>
  JSON.stringify({
    barebone: 1, id: "hh", name: "Hh", version: "1.0.0", start_url: "./index.html",
    capabilities: caps, handles, ...extra,
  });

test("FL714 accepts valid handles and FL705 knows the field", () => {
  const diags = lint({ "manifest.json": handlesManifest({ mimeTypes: ["image/*", "application/pdf"], schemes: ["web+barebone", "mailto"] }) });
  expect(ofId(diags, "FL714")).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
  expect(ofId(lint({ "manifest.json": handlesManifest({ schemes: ["web+barebone"] }, []) }), "FL714")).toHaveLength(0);
  // The old web+fl scheme no longer reaches the app.
  expect(ofId(lint({ "manifest.json": handlesManifest({ schemes: ["web+fl"] }, []) }), "FL714").map((d) => d.severity)).toEqual(["warn"]);
});

test("FL714 rejects bad entries and more than 16", () => {
  const bad = [
    { mimeTypes: ["*/*"] }, { mimeTypes: ["image"] }, { mimeTypes: ["Image/PNG"] }, { mimeTypes: [3] },
    { mimeTypes: "image/*" }, { schemes: ["https"] }, { schemes: ["web+"] }, { schemes: ["web+Foo"] },
    { links: ["http://a.example"] }, { links: ["https://localhost"] }, { links: ["https://A.example"] },
    { mimeTypes: Array.from({ length: 17 }, (_, i) => `image/x${i}`) },
  ];
  for (const handles of bad) {
    const errors = ofId(lint({ "manifest.json": handlesManifest(handles) }), "FL714").filter((d) => d.severity === "error");
    expect(errors.length).toBe(1);
  }
  expect(ofId(lint({ "manifest.json": handlesManifest(["image/*"]) }), "FL714").length).toBe(1);
});

test("FL714 requires share.receive for mimeTypes and warns about inert schemes and links", () => {
  const missing = lint({ "manifest.json": handlesManifest({ mimeTypes: ["image/*"] }, []) });
  expect(ofId(missing, "FL714").map((d) => d.severity)).toEqual(["error"]);
  const inert = ofId(lint({ "manifest.json": handlesManifest({ schemes: ["web+notes"], links: ["https://notes.example"] }) }), "FL714");
  expect(inert.map((d) => d.severity)).toEqual(["warn", "warn"]);
});

// Manifest wallpaper {page}; needs the wallpaper capability.
const wpManifest = (wallpaper, caps = [{ id: "android.wallpaper", reason: "Draw a clock as your home screen wallpaper" }], extra = {}) =>
  JSON.stringify({
    barebone: 1, id: "wp", name: "Wp", version: "1.0.0", start_url: "./index.html",
    capabilities: caps, wallpaper, ...extra,
  });

test("FL715 accepts a valid wallpaper and FL705 knows the field", () => {
  const diags = lint({ "manifest.json": wpManifest({ page: "./wallpaper.html" }) });
  expect(ofId(diags, "FL715")).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
  expect(ofId(lint({ "manifest.json": wpManifest({ page: "/wp/clock.htm" }) }), "FL715")).toHaveLength(0);
});

test("FL715 rejects bad wallpaper pages", () => {
  const bad = ["wallpaper.html", "../w.html", "./../w.html", "//cdn.example.com/w.html", "https://x.example.com/w.html",
    "/_barebone/v1/w.html", "./_BAREBONE/w.html", "/w.js", "/w.html?x=1", "/w.html#a", "/w x.html", "./a//w.html", "/<x>.html", "", 7];
  for (const page of bad) {
    const diags = lint({ "manifest.json": wpManifest({ page }) });
    expect(ofId(diags, "FL715").length).toBe(1);
  }
  expect(ofId(lint({ "manifest.json": wpManifest({}) }), "FL715").length).toBe(1);
  expect(ofId(lint({ "manifest.json": wpManifest("./w.html") }), "FL715").length).toBe(1);
});

test("FL715 requires the wallpaper capability", () => {
  const diags = lint({ "manifest.json": wpManifest({ page: "./w.html" }, []) });
  expect(ofId(diags, "FL715").map((d) => d.message)).toEqual(["wallpaper needs the android.wallpaper capability"]);
});

test("FL303 treats the manifest wallpaper page as an entry point", () => {
  const files = {
    "manifest.json": wpManifest({ page: "./wallpaper/index.html" }),
    "index.html": "<!doctype html><html><body></body></html>",
    "wallpaper/index.html": '<!doctype html><html><body><script type="module" src="./main.js"></script></body></html>',
    "wallpaper/main.js": "import { x } from '../clock.js';\n",
    "clock.js": "export const x = 1;\n",
    "stray.js": "export const y = 1;\n",
  };
  expect(ofId(lint(files), "FL303").map((d) => d.path)).toEqual(["stray.js"]);
});

// Manifest keyboard {page}; needs the ime capability.
const kbManifest = (keyboard, caps = [{ id: "android.ime", reason: "Type with a simple keyboard in any app" }], extra = {}) =>
  JSON.stringify({
    barebone: 1, id: "kb", name: "Kb", version: "1.0.0", start_url: "./index.html",
    capabilities: caps, keyboard, ...extra,
  });

test("FL716 accepts a valid keyboard and FL705 knows the field", () => {
  const diags = lint({ "manifest.json": kbManifest({ page: "./keyboard/index.html" }) });
  expect(ofId(diags, "FL716")).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
});

test("FL716 rejects bad keyboard pages", () => {
  const bad = ["keyboard.html", "../k.html", "//cdn.example.com/k.html", "/_barebone/v1/k.html", "/k.js", "/k.html?x=1", "", 7];
  for (const page of bad) {
    expect(ofId(lint({ "manifest.json": kbManifest({ page }) }), "FL716").length).toBe(1);
  }
  expect(ofId(lint({ "manifest.json": kbManifest({}) }), "FL716").length).toBe(1);
  expect(ofId(lint({ "manifest.json": kbManifest("./k.html") }), "FL716").length).toBe(1);
});

test("FL716 requires the ime capability", () => {
  const diags = lint({ "manifest.json": kbManifest({ page: "./k.html" }, []) });
  expect(ofId(diags, "FL716").map((d) => d.message)).toEqual(["keyboard needs the android.ime capability"]);
});

test("FL303 treats the manifest keyboard page as an entry point", () => {
  const files = {
    "manifest.json": kbManifest({ page: "./keyboard/index.html" }),
    "index.html": "<!doctype html><html><body></body></html>",
    "keyboard/index.html": '<!doctype html><html><body><script type="module" src="./main.js"></script></body></html>',
    "keyboard/main.js": "export const k = 1;\n",
    "stray.js": "export const y = 1;\n",
  };
  expect(ofId(lint(files), "FL303").map((d) => d.path)).toEqual(["stray.js"]);
});

const RUNTIME_HEAD = [
  "<!doctype html><html lang=\"en\"><head>",
  "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">",
  "<link rel=\"stylesheet\" href=\"/_barebone/v1/base.css\">",
  "<link rel=\"stylesheet\" href=\"/_barebone/v1/tokens.css\">",
  "<link rel=\"stylesheet\" href=\"/_barebone/v1/components.css\">",
  "<link rel=\"stylesheet\" href=\"/_barebone/v1/theme.css\">",
  "<link rel=\"stylesheet\" href=\"./app.css\">",
  "<script type=\"module\" src=\"./main.js\"></script>",
  "</head><body>",
];

test("FL603 requires base, tokens, components, theme in that order", () => {
  const html = (links) => ["<!doctype html><html lang=\"en\"><head>",
    "<meta name=\"viewport\" content=\"width=device-width, viewport-fit=cover\">",
    ...links.map((h) => `<link rel="stylesheet" href="${h}">`),
    "<script type=\"module\" src=\"./main.js\"></script></head></html>"].join("");
  const ok = lint({ "index.html": html(["/_barebone/v1/base.css", "/_barebone/v1/tokens.css", "/_barebone/v1/components.css", "/_barebone/v1/theme.css"]) });
  expect(ofId(ok, "FL603")).toHaveLength(0);
  const swapped = lint({ "index.html": html(["/_barebone/v1/tokens.css", "/_barebone/v1/base.css", "/_barebone/v1/components.css", "/_barebone/v1/theme.css"]) });
  expect(ofId(swapped, "FL603")[0]).toMatchObject({ severity: "error", message: "runtime CSS must link base.css, tokens.css, components.css, theme.css in that order" });
  const missingTokens = lint({ "index.html": html(["/_barebone/v1/base.css", "/_barebone/v1/components.css", "/_barebone/v1/theme.css"]) });
  expect(ofId(missingTokens, "FL603")).toHaveLength(1);
});

test("FL603 ignores modulepreload links between the runtime stylesheets", () => {
  // Preloads are not stylesheets, so they must not count as app CSS or break the runtime order.
  const diags = lint({ "index.html": ["<!doctype html><html lang=\"en\"><head>",
    "<meta name=\"viewport\" content=\"width=device-width, viewport-fit=cover\">",
    "<link rel=\"stylesheet\" href=\"/_barebone/v1/base.css\">",
    "<link rel=\"stylesheet\" href=\"/_barebone/v1/tokens.css\">",
    "<link rel=\"stylesheet\" href=\"/_barebone/v1/components.css\">",
    "<link rel=\"stylesheet\" href=\"/_barebone/v1/theme.css\">",
    "<link rel=\"modulepreload\" href=\"/_barebone/v1/motion.js\">",
    "<link rel=\"modulepreload\" href=\"./app.js\">",
    "<link rel=\"stylesheet\" href=\"./app.css\">",
    "<script type=\"module\" src=\"./main.js\"></script></head></html>"].join("") });
  expect(ofId(diags, "FL603")).toHaveLength(0);
});

test("FL616 warns on accent tokens outside the allowed selectors", () => {
  const diags = lint({
    "app.css": "@layer bb.components {\n  .bb-btn[data-primary] { background: var(--bb-accent); color: var(--bb-on-accent); }\n  .note { color: var(--bb-accent); }\n  .bb-tabbar > [aria-current]::after { background: var(--bb-accent); }\n}\n",
  });
  const hits = ofId(diags, "FL616");
  expect(hits.map((d) => [d.line, d.severity])).toEqual([[3, "warn"]]);
});

test("FL638 treats retired shim names as unknown tokens and suggests the current one", () => {
  const diags = lint({ "app.css": "@layer bb.components {\n  .a { color: var(--bb-color-primary); background: var(--bb-surface); }\n}\n" });
  expect(ofId(diags, "FL619")).toHaveLength(0);
  expect(ofId(diags, "FL638").map((d) => d.message.split(";")[0])).toEqual([
    "--bb-color-primary is not a design token, so the value silently falls back",
    "--bb-surface is not a design token, so the value silently falls back",
  ]);
});

test("FL638 flags var(--bb-x) that is not a real token and suggests the nearest", () => {
  const diags = lint({ "app.css": "@layer bb.components {\n  .a { padding: var(--bb-space-2); color: var(--bb-on-surface); font-size: var(--bb-font-size-lg); gap: var(--bb-space-s); width: var(--bb-min, 4rem); }\n}\n" });
  const hits = ofId(diags, "FL638");
  expect(hits.map((d) => d.severity)).toEqual(["error", "error", "error"]);
  expect(hits[0].message).toContain("--bb-space-2");
  expect(hits[0].message).toMatch(/var\(--bb-space-/);
  expect(hits[1].message).toContain("--bb-label");
});

test("FL638 also covers HTML and JS strings, and a --bb-x declared in the same file passes", () => {
  const html = lint({ "index.html": '<!DOCTYPE html><html lang="en"><body><div style="padding: var(--bb-nope)"></div></body></html>' });
  expect(ofId(html, "FL638").length).toBe(1);
  const js = lint({ "main.js": 'el.style.padding = "var(--bb-space-9)";\n' });
  expect(ofId(js, "FL638").length).toBe(1);
  const local = lint({ "app.css": "@layer bb.components {\n  .a { --bb-mine: 1px; padding: var(--bb-mine); }\n}\n" });
  expect(ofId(local, "FL638").length).toBe(0);
});

test("FL638 theme token list matches Palette.kt", async () => {
  const { THEME_TOKENS } = await import("../src/design.js");
  const kt = await Bun.file(new URL("../../../android/app/src/main/java/app/barebone/config/Palette.kt", import.meta.url)).text();
  const names = [...kt.matchAll(/"(--bb-[a-z0-9-]+):/g)].map((m) => m[1]);
  for (const n of names) expect(THEME_TOKENS).toContain(n);
});

test("background trigger names match BareboneManifest.kt", async () => {
  const kotlin = (path) => Bun.file(new URL(`../../../android/app/src/main/java/app/barebone/${path}`, import.meta.url)).text();
  const manifest = await kotlin("registry/BareboneManifest.kt");
  const base = manifest.match(/val BACKGROUND_TRIGGERS: Set<String> =\s*setOf\(([^)]*)\)/)[1];
  const names = new Set([...base.matchAll(/"([^"]+)"/g)].map((m) => m[1]));
  expect([...BACKGROUND_TRIGGERS].sort()).toEqual([...names].sort());
});

test("FL617 wants an icon and text next to the error colour", () => {
  const diags = lint({
    "index.html": [...RUNTIME_HEAD,
      "<div class=\"bb-alert\" data-tone=\"error\"><span>Failed</span></div>",
      "<div class=\"bb-alert\" data-tone=\"error\"><svg class=\"bb-icon\"><path d=\"M0 0\"/></svg><span>Failed</span></div>",
      "</body></html>"].join(""),
    "app.css": "@layer bb.components { .a { color: var(--bb-label); } }\n",
  });
  expect(ofId(diags, "FL617")).toHaveLength(1);
});

test("FL618 flags a unicode glyph used as an icon button", () => {
  const diags = lint({
    "index.html": [...RUNTIME_HEAD, "<button type=\"button\" aria-label=\"Back\">‹</button>", "<button type=\"button\" aria-label=\"Close\">&times;</button>", "<button type=\"button\"><bb-icon name=\"x\"></bb-icon></button>", "</body></html>"].join(""),
  });
  expect(ofId(diags, "FL618")).toHaveLength(2);
});

test("FL627, FL628 and FL631 keep motion behind tokens", () => {
  const diags = lint({
    "app.css": "@layer bb.components {\n  .a { transition: opacity 200ms ease; }\n  .b { transition: opacity var(--bb-duration-s) var(--bb-ease); }\n  .c { animation: spin 1s cubic-bezier(.2, 0, 0, 1); }\n}\n@keyframes spin { to { opacity: 0; } }\n",
  });
  expect(ofId(diags, "FL631")).toHaveLength(2);
  expect(ofId(diags, "FL628").map((d) => d.message)).toEqual(["raw cubic-bezier() easing; use var(--bb-ease*) or a spring token"]);
  expect(ofId(diags, "FL627")).toHaveLength(1);
});

test("FL629 flags rules outside a layer, but not @layer statements", () => {
  const diags = lint({
    "app.css": "@layer bb.components, bb.utilities;\n@layer bb.components {\n  .a { color: var(--bb-label); }\n}\n.loose { color: var(--bb-label); }\n",
  });
  expect(ofId(diags, "FL629").map((d) => d.line)).toEqual([5]);
});

test("FL610 flags an oklch literal but not color-mix of tokens", () => {
  const diags = lint({
    "app.css": "@layer bb.components {\n  .a { color: oklch(0.58 0.21 27); background: color-mix(in oklch, var(--bb-bg) 60%, transparent); }\n}\n",
  });
  expect(ofId(diags, "FL610").map((d) => d.severity)).toEqual(["error"]);
});

test("FL630 warns on a second primary button in one screen", () => {
  const diags = lint({
    "index.html": [...RUNTIME_HEAD, "<button class=\"bb-btn\" data-primary>One</button>", "<button class=\"bb-btn\" data-primary>Two</button>", "</body></html>"].join(""),
  });
  expect(ofId(diags, "FL630")).toHaveLength(1);
});

test("FL630 counts a dialog or sheet as its own screen", () => {
  const dlg = "<dialog class=\"bb-sheet\"><button class=\"bb-btn\" data-primary>Save</button></dialog>";
  const ok = lint({ "index.html": [...RUNTIME_HEAD, "<button class=\"bb-btn\" data-primary>One</button>", dlg, "</body></html>"].join("") });
  expect(ofId(ok, "FL630")).toHaveLength(0);
  const bad = lint({ "index.html": [...RUNTIME_HEAD, dlg.replace("</dialog>", "<button class=\"bb-btn\" data-primary>Two</button></dialog>"), "</body></html>"].join("") });
  expect(ofId(bad, "FL630")).toHaveLength(1);
});

test("FL630 counts a [hidden] view as its own screen", () => {
  const view = (inner) => `<section class="a" hidden><div>${inner}</div></section>`;
  const btn = "<button class=\"bb-btn\" data-primary>X</button>";
  const ok = lint({ "index.html": [...RUNTIME_HEAD, btn, view(btn), "</body></html>"].join("") });
  expect(ofId(ok, "FL630")).toHaveLength(0);
  const cls = lint({ "index.html": [...RUNTIME_HEAD, btn, `<section class="x hidden">${btn}</section>`, "</body></html>"].join("") });
  expect(ofId(cls, "FL630")).toHaveLength(1);
  const bad = lint({ "index.html": [...RUNTIME_HEAD, btn, view(btn + btn), "</body></html>"].join("") });
  expect(ofId(bad, "FL630")).toHaveLength(1);
});

test("FL617 accepts an alert whose text JS fills when it is marked data-bb-text or aria-live", () => {
  const alert = (extra) => `<div class="bb-alert" data-tone="error" ${extra}><bb-icon name="circle-alert" aria-hidden="true"></bb-icon><span></span></div>`;
  const bad = lint({ "index.html": [...RUNTIME_HEAD, alert(""), "</body></html>"].join("") });
  expect(ofId(bad, "FL617")).toHaveLength(1);
  for (const mark of ["data-bb-text", "aria-live=\"polite\""]) {
    const ok = lint({ "index.html": [...RUNTIME_HEAD, alert(mark), "</body></html>"].join("") });
    expect(ofId(ok, "FL617")).toHaveLength(0);
  }
});

test("FL303 treats the manifest background module as an entry point", () => {
  const files = {
    "index.html": "<!doctype html><html><head><title>t</title></head><body><script type=\"module\" src=\"./main.js\"></script></body></html>",
    "main.js": "// main\n",
    "bg.js": "// background\nimport './store.js';\n",
    "store.js": "// store\n",
    "stray.js": "// stray\n",
    "manifest.json": JSON.stringify({ barebone: 1, id: "x", background: { module: "./bg.js", triggers: ["notification"] } }),
  };
  expect(ofId(lint(files), "FL303").map((d) => d.path)).toEqual(["stray.js"]);
});

test("FL403 flags raw localStorage reads and writes, guarded or not", () => {
  const guarded = "function load() {\n  try { return JSON.parse(localStorage.getItem('notes')) ?? []; } catch (e) { return []; }\n}\n";
  expect(ofId(lint({ "main.js": guarded }), "FL403").map((d) => d.line)).toEqual([2]);
  expect(ofId(lint({ "main.js": guarded + "localStorage.setItem('notes', '[]');\n" }), "FL403").map((d) => d.line)).toEqual([2, 4]);
  expect(ofId(lint({ "main.js": "const v = localStorage.getItem('x');\n" }), "FL403")).toHaveLength(1);
});

test("FL614 accepts documented component hook properties", () => {
  const css = "@layer bb.components {\n  .stats { --bb-min: 8rem; --bb-pad: 8px; --bb-radius-outer: var(--bb-radius-sm); }\n  .bar { --bb-value: 40%; --bb-segs: 4; }\n  :root { --bb-label: red; }\n}\n";
  expect(ofId(lint({ "app.css": css }), "FL614").map((d) => d.line)).toEqual([4]);
});

test("FL613 accepts the full radius token and 0 in shorthands", () => {
  const css = "@layer bb.components {\n  .dot { border-radius: var(--bb-radius-full); }\n  .tab { border-radius: var(--bb-radius-md) var(--bb-radius-md) 0 0; }\n  .flat { border-radius: 0; }\n  .bad { border-radius: 50%; }\n}\n";
  expect(ofId(lint({ "app.css": css }), "FL613").map((d) => d.line)).toEqual([5]);
});

test("FL616 flags an accent read in JS unless the file marks data-live", () => {
  const bare = "const c = getComputedStyle(document.documentElement).getPropertyValue('--bb-accent');\n";
  expect(ofId(lint({ "main.js": bare }), "FL616")).toHaveLength(1);
  const live = bare + "el.toggleAttribute('data-live', true);\n";
  expect(ofId(lint({ "main.js": live }), "FL616")).toHaveLength(0);
});

test("FL632 flags an icon name that is not in the sprite, with the nearest names", () => {
  const diags = lint({
    "index.html": [...RUNTIME_HEAD, "<bb-icon name=\"shiled\" aria-hidden=\"true\"></bb-icon>", "<bb-icon name=\"shield\" aria-hidden=\"true\"></bb-icon>", "</body></html>"].join(""),
    "main.js": "const t = '<bb-icon name=\"flaem\"></bb-icon>';\nconst ok = '<bb-icon name=\"${n}\"></bb-icon>';\nexport { t, ok };\n",
  });
  const hits = ofId(diags, "FL632");
  expect(hits).toHaveLength(2);
  expect(hits[0].message).toContain("Nearest: shield");
  expect(hits.some((d) => d.message.includes("flame"))).toBe(true);
});

test("FL633 warns on a button whose id and class never appear in the JS", () => {
  const html = '<button id="save" class="bb-btn">Save</button><button id="add" class="bb-btn">Add</button><button class="bb-btn" data-action="clear">Clear</button>';
  const diags = lint({ "index.html": html, "main.js": "// h\ndocument.getElementById('save').addEventListener('click', () => {});\n" });
  const hits = ofId(diags, "FL633");
  expect(hits.length).toBe(2);
  expect(hits[0].message).toContain("add");
  expect(hits[1].message).toContain("clear");
  expect(hits.every((h) => h.severity === "warn")).toBe(true);
});

test("FL633 stays quiet when wired, delegated, in a form, or linted without JS", () => {
  const html = '<form><button class="bb-btn">Go</button></form><button id="a" class="bb-btn">A</button><button class="bb-btn">Bare</button>';
  expect(ofId(lint({ "index.html": html, "main.js": "$('#a').onclick = go;" }), "FL633").length).toBe(0);
  expect(ofId(lint({ "index.html": html, "main.js": "root.addEventListener('click', (e) => e.target.closest('button'));" }), "FL633").length).toBe(0);
  expect(ofId(lint({ "index.html": '<button id="x" class="bb-btn">X</button>' }), "FL633").length).toBe(0);
});

// W1: manifest widget {page, sizes}; no capability needed. Canvas forbids it.
const widgetManifest = (widget, extra = {}) =>
  JSON.stringify({
    barebone: 1, id: "wg", name: "Wg", version: "1.0.0", start_url: "./index.html",
    capabilities: [], widget, ...extra,
  });

test("FL717 accepts a valid widget and FL705 knows the field", () => {
  const diags = lint({ "manifest.json": widgetManifest({ page: "./widget.html", sizes: ["2x1", "2x2", "4x2"] }) });
  expect(ofId(diags, "FL717")).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
  expect(ofId(lint({ "manifest.json": widgetManifest({ page: "/w/x.htm", sizes: ["1x1", "4x1"] }) }), "FL717")).toHaveLength(0);
});

test("FL717 rejects bad widget pages, sizes and shapes", () => {
  const badPages = ["widget.html", "../w.html", "//cdn.example.com/w.html", "/_barebone/w.html", "./w.js"];
  for (const page of badPages) {
    expect(ofId(lint({ "manifest.json": widgetManifest({ page, sizes: ["2x1"] }) }), "FL717").length).toBe(1);
  }
  const badSizes = [[], ["3x3"], ["2X1"], ["2x1", "5x1"], [2], "2x1"];
  for (const sizes of badSizes) {
    expect(ofId(lint({ "manifest.json": widgetManifest({ page: "./w.html", sizes }) }), "FL717").length).toBeGreaterThan(0);
  }
  expect(ofId(lint({ "manifest.json": widgetManifest({ page: "./w.html" }) }), "FL717").length).toBe(1);
  expect(ofId(lint({ "manifest.json": widgetManifest("./w.html") }), "FL717").length).toBe(1);
});

test("FL717 checks the widget and FL303 treats the widget page as an entry point", () => {
  const files = {
    "manifest.json": widgetManifest({ page: "./widget/index.html", sizes: ["2x1"] }),
    "index.html": "<!doctype html><html><body></body></html>",
    "widget/index.html": '<!doctype html><html><body><script type="module" src="./main.js"></script></body></html>',
    "widget/main.js": "export const x = 1;\n",
  };
  expect(ofId(lint(files), "FL303")).toHaveLength(0);
});

// W5: manifest `tools` (FL718) and their handler files.
const toolsManifest = (tools, extra = {}) =>
  JSON.stringify({ barebone: 1, id: "tool-app", name: "Tool app", version: "1.0.0", start_url: "./index.html", capabilities: [], tools, ...extra });
const okTool = (over = {}) => ({
  name: "convert",
  description: "Convert a length between units.",
  params: { type: "object", properties: { value: { type: "number" }, to: { type: "string", enum: ["km", "mi"] } }, required: ["value"] },
  handler: "./tools.js#convert",
  ...over,
});
const toolFiles = (tools, handlerSource = "export function convert(p) { return p.value; }\n", extra = {}) => ({
  "manifest.json": toolsManifest(tools, extra),
  "index.html": "<!doctype html><html><body></body></html>",
  "tools.js": handlerSource,
});

test("FL718 accepts valid tools and FL705 knows the field", () => {
  const diags = lint(toolFiles([okTool(), okTool({ name: "calc", handler: { isolate: "./calc.js#calc" } })], undefined));
  expect(ofId(diags, "FL718").filter((d) => d.path === "manifest.json" && !d.message.includes("calc.js"))).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
});

test("FL718 rejects bad names, descriptions, duplicates, handlers and shapes", () => {
  const bad = [
    okTool({ name: "Convert" }), okTool({ name: "1x" }), okTool({ name: "a".repeat(33) }), okTool({ name: "a-b" }),
    okTool({ description: "" }), okTool({ description: "x".repeat(301) }),
    okTool({ handler: "tools.js#convert" }), okTool({ handler: "./tools.js" }), okTool({ handler: "./tools.css#convert" }),
    okTool({ handler: "../tools.js#convert" }), okTool({ handler: "./tools.js#1x" }), okTool({ handler: { isolate: "./t.js" } }),
    okTool({ handler: { other: "./t.js#f" } }), okTool({ handler: 5 }), "text",
    okTool({ handler: "/./_barebone/v1/store.js#f" }), okTool({ handler: "./a/../_barebone/x.js#f" }), okTool({ handler: "./_barebone/x.js#f" }),
    okTool({ handler: "/_BAREBONE/x.js#f" }), okTool({ handler: "./%5fbarebone/x.js#f" }), okTool({ handler: "./%2e%2e/x.js#f" }),
    okTool({ handler: { isolate: "/./_barebone/x.js#f" } }),
  ];
  for (const tool of bad) {
    expect(ofId(lint({ "manifest.json": toolsManifest([tool]) }), "FL718").length).toBeGreaterThan(0);
  }
  expect(ofId(lint({ "manifest.json": toolsManifest([okTool(), okTool()]) }), "FL718").length).toBe(1);
  expect(ofId(lint({ "manifest.json": toolsManifest("nope") }), "FL718").length).toBe(1);
  const nine = Array.from({ length: 9 }, (_, i) => okTool({ name: `t${i}` }));
  expect(ofId(lint({ "manifest.json": toolsManifest(nine) }), "FL718").length).toBe(1);
});

test("FL713 and FL718 normalise dot segments before the /_barebone/ check", () => {
  expect(ofId(lint({ "manifest.json": bgManifest({ module: "/./_barebone/x.js", triggers: [] }) }), "FL713").length).toBe(1);
  expect(ofId(lint({ "manifest.json": bgManifest({ module: "./a/./b.js", triggers: [] }) }), "FL713")).toHaveLength(0);
  // "./a/./tools.js" is the same file as a/tools.js
  const files = { ...toolFiles([okTool({ handler: "./a/./tools.js#convert" })]), "a/tools.js": "export function convert(p) { return p.value; }\n" };
  expect(ofId(lint(files), "FL718").filter((d) => d.message.includes("not in the package"))).toHaveLength(0);
});

test("FL718 holds params to the small JSON-schema subset", () => {
  const badParams = [
    { type: "array" }, { type: "object", properties: { a: { type: "object" } } },
    { type: "object", properties: { a: { type: "string", pattern: "x" } } },
    { type: "object", properties: { a: { type: "array", items: { type: "array" } } } },
    { type: "object", properties: { a: { type: "array" } } },
    { type: "object", properties: { "bad name": { type: "string" } } },
    { type: "object", properties: { a: { type: "string" } }, required: ["b"] },
    { type: "object", properties: { a: { type: "string", enum: [1] } } },
    { type: "object", properties: { a: { type: "string", minimum: 1 } } },
    { type: "object", properties: { a: { type: "number", maxLength: 3 } } },
    { type: "object", oneOf: [] },
    { type: "object", properties: Object.fromEntries(Array.from({ length: 13 }, (_, i) => [`p${i}`, { type: "string" }])) },
  ];
  for (const params of badParams) {
    expect(ofId(lint({ "manifest.json": toolsManifest([okTool({ params })]) }), "FL718").length).toBeGreaterThan(0);
  }
  const good = { type: "object", properties: { a: { type: "array", items: { type: "integer" }, description: "ids" }, b: { type: "string", maxLength: 40 }, c: { type: "integer", minimum: 0, maximum: 9 } } };
  expect(ofId(lint({ "manifest.json": toolsManifest([okTool({ params: good })]) }), "FL718")).toHaveLength(0);
  expect(ofId(lint({ "manifest.json": toolsManifest([okTool({ params: undefined })]) }), "FL718")).toHaveLength(0);
});

test("FL718: handler files are entry points, not FL303 orphans", () => {
  expect(ofId(lint(toolFiles([okTool()])), "FL303")).toHaveLength(0);
});

test("FL718 checks the handler files of a whole package", () => {
  expect(ofId(lint(toolFiles([okTool()])), "FL718")).toHaveLength(0);
  const noFile = toolFiles([okTool()]);
  delete noFile["tools.js"];
  expect(ofId(lint(noFile), "FL718").some((d) => d.message.includes("not in the package"))).toBe(true);
  // A page handler that never exports its function is a warning.
  const warn = ofId(lint(toolFiles([okTool()], "function convert(p) { return 1; }\n")), "FL718");
  expect(warn.length).toBe(1);
  expect(warn[0].severity).toBe("warn");
  // Manifest alone (manifest.json written before tools.js) does not complain about the missing file.
  expect(ofId(lint({ "manifest.json": toolsManifest([okTool()]) }), "FL718")).toHaveLength(0);
});

test("FL718: an isolate handler must be a plain synchronous script defining its function", () => {
  const iso = (src, name = "calc") => lint(toolFiles([okTool({ name, handler: { isolate: `./tools.js#${name}` } })], src));
  expect(ofId(iso("function calc(p) { return p.value * 2; }\n"), "FL718")).toHaveLength(0);
  expect(ofId(iso("const calc = (p) => ({ x: p.value });\n"), "FL718")).toHaveLength(0);
  const modules = ofId(iso("export function calc(p) { return 1; }\n"), "FL718");
  expect(modules.some((d) => d.severity === "error" && d.message.includes("plain script"))).toBe(true);
  expect(ofId(iso("import { x } from './x.js';\nfunction calc(p) { return x; }\n"), "FL718").some((d) => d.message.includes("plain script"))).toBe(true);
  expect(ofId(iso("// export is a word here\nfunction calc(p) { return 1; }\n"), "FL718")).toHaveLength(0);
  expect(ofId(iso("function other() {}\n"), "FL718").some((d) => d.message.includes("must define"))).toBe(true);
  expect(ofId(iso("async function calc(p) { return 1; }\n"), "FL718").some((d) => d.message.includes("synchronous"))).toBe(true);
});

// FL634-FL636: apps that declare a widget page.
function widgetPkg(js, css = "") {
  return {
    "manifest.json": widgetManifest({ page: "./widget.html", sizes: ["2x1"] }),
    "widget.html": "<!doctype html><html lang=\"en\"></html>",
    "widget.js": js,
    ...(css ? { "widget.css": css } : {}),
  };
}

test("FL634 errors on a requestAnimationFrame loop that schedules itself with no cancel", () => {
  const named = "function tick() { draw(); requestAnimationFrame(tick); }\nrequestAnimationFrame(tick);\n";
  expect(ofId(lint(widgetPkg(named)), "FL634")).toHaveLength(1);
  const inline = "requestAnimationFrame(function step() { draw(); requestAnimationFrame(step); });\n";
  expect(ofId(lint(widgetPkg(inline)), "FL634")).toHaveLength(1);
  const arrow = "const loop = () => { draw(); requestAnimationFrame(loop); };\nrequestAnimationFrame(loop);\n";
  expect(ofId(lint(widgetPkg(arrow)), "FL634")).toHaveLength(1);
});

test("FL634 accepts a single frame, a loop with cancelAnimationFrame, and an app with no widget", () => {
  expect(ofId(lint(widgetPkg("requestAnimationFrame(() => draw());\n")), "FL634")).toHaveLength(0);
  const stoppable = "let id;\nfunction tick() { draw(); id = requestAnimationFrame(tick); }\nid = requestAnimationFrame(tick);\n"
    + "function stop() { cancelAnimationFrame(id); }\n";
  expect(ofId(lint(widgetPkg(stoppable)), "FL634")).toHaveLength(0);
  const loop = "function tick() { requestAnimationFrame(tick); }\nrequestAnimationFrame(tick);\n";
  expect(ofId(lint({ "index.html": "<!doctype html><html lang=\"en\"></html>", "main.js": loop }, { profile: "myapp" }), "FL634")).toHaveLength(0);
});

test("FL635 warns on a timer under 5000 ms in a widget, and not on a longer one", () => {
  expect(ofId(lint(widgetPkg("setInterval(refresh, 1000);\n")), "FL635")).toHaveLength(1);
  expect(ofId(lint(widgetPkg("setTimeout(() => go(), 4999);\n")), "FL635")).toHaveLength(1);
  expect(ofId(lint(widgetPkg("setInterval(refresh, 60000);\nsetTimeout(go, 5000);\n")), "FL635")).toHaveLength(0);
  expect(ofId(lint(widgetPkg("setInterval(refresh, delay);\n")), "FL635")).toHaveLength(0);
  expect(ofId(lint({ "index.html": "<!doctype html><html lang=\"en\"></html>", "main.js": "setInterval(f, 100);\n" }), "FL635")).toHaveLength(0);
});

test("FL636 warns on blur over 8px and on backdrop-filter in widget CSS, not on small blur", () => {
  expect(ofId(lint(widgetPkg("", ".a { filter: blur(12px); }\n")), "FL636")).toHaveLength(1);
  expect(ofId(lint(widgetPkg("", ".a { filter: blur(8px); }\n")), "FL636")).toHaveLength(0);
  expect(ofId(lint(widgetPkg("", ".a { backdrop-filter: blur(4px); }\n")), "FL636")).toHaveLength(1);
  expect(ofId(lint(widgetPkg("", ".a { backdrop-filter: none; }\n")), "FL636")).toHaveLength(0);
});

// Manifest passkeys {rpIds} for the passkeys capability.
const passkeysManifest = (passkeys, caps = [{ id: "passkeys", reason: "Sign in to your account with a passkey" }], extra = {}) =>
  JSON.stringify({
    barebone: 1, id: "pk", name: "Pk", version: "1.0.0", start_url: "./index.html",
    capabilities: caps, ...(passkeys === undefined ? {} : { passkeys }), ...extra,
  });

test("FL719 accepts valid passkeys and FL705 knows the field", () => {
  const diags = lint({ "manifest.json": passkeysManifest({ rpIds: ["example.com", "login.example.co.uk"] }) });
  expect(ofId(diags, "FL719")).toHaveLength(0);
  expect(ofId(diags, "FL705")).toHaveLength(0);
});

test("FL719 rejects bad rpIds, more than 4, and a missing pair", () => {
  const bad = [
    { rpIds: ["Example.com"] }, { rpIds: ["localhost"] }, { rpIds: ["10.0.0.1"] }, { rpIds: ["example"] },
    { rpIds: ["abc.app.barebone.internal"] }, { rpIds: ["printer.local"] }, { rpIds: ["foo.test"] }, { rpIds: ["a.localhost"] },
    { rpIds: ["https://example.com"] }, { rpIds: ["-x.com"] }, { rpIds: [3] }, { rpIds: [] }, { rpIds: "example.com" }, [],
    { rpIds: ["a.com", "b.com", "c.com", "d.com", "e.com"] },
  ];
  for (const passkeys of bad) {
    expect(ofId(lint({ "manifest.json": passkeysManifest(passkeys) }), "FL719").length).toBeGreaterThan(0);
  }
  // passkeys without the capability, and the capability without passkeys.
  expect(ofId(lint({ "manifest.json": passkeysManifest({ rpIds: ["example.com"] }, []) }), "FL719")).toHaveLength(1);
  expect(ofId(lint({ "manifest.json": passkeysManifest(undefined) }), "FL719")).toHaveLength(1);
});

// FL208 / FL209: shapes from bridge-catalog.json (`methods.<m>.args`, `events.<e>`).
const shapeCatalog = {
  capabilities: {
    "ble.peripheral": { methods: ["ble.serverNotify"], events: ["ble.serverSubscription"] },
    "android.sms.read": { methods: ["android.sms.listMessages"], events: ["android.sms.received"] },
  },
  methods: {
    "ble.serverNotify": { args: { service: "string", characteristic: "string", base64: "string", deviceId: "string?", confirm: "string?" }, returns: "{sent}" },
    "android.sms.listMessages": { args: { threadId: "string?", limit: "number?", offset: "number?" }, returns: "{id}[]" },
    "ble.scanStop": { args: {}, returns: "null" },
  },
  events: {
    "ble.serverSubscription": { payload: { deviceId: "string", service: "string", characteristic: "string", subscribed: "boolean", mode: "string?" }, platforms: { android: true } },
    "android.sms.received": { payload: { from: "string", body: "string", timestamp: "number" }, platforms: { android: true } },
  },
};

test("FL208 flags an argument the method's shape does not list", () => {
  const diags = lint({
    "main.js": `// x
await call('ble.serverNotify', { service: s, characteristic, base64, response: true, ...extra });
await call('android.sms.listMessages', { threadId, limit: 20, 'page': 2, [k]: 1 });
await barebone.invoke('ble.scanStop', { all: true });
`,
  }, { catalog: shapeCatalog });
  const hits = ofId(diags, "FL208");
  expect(hits.map((d) => [d.line, d.severity])).toEqual([[2, "error"], [3, "error"], [4, "error"]]);
  expect(hits[0].message).toBe('ble.serverNotify has no argument "response" (it takes service, characteristic, base64, deviceId, confirm); the bridge rejects it with invalid_args');
  expect(hits[1].message).toContain('no argument "page"');
  expect(hits[2].message).toContain("(it takes none)");
});

test("FL208 is silent for known arguments, non-literal args and unknown methods", () => {
  const diags = lint({
    "main.js": `// x
await call('android.sms.listMessages', { threadId: t, limit: 5, offset: 0 });
await call('android.sms.listMessages', opts);
await call('made.up', { anything: 1 });
fn.call(thisArg, { x: 1 });
`,
  }, { catalog: shapeCatalog });
  expect(ofId(diags, "FL208")).toEqual([]);
});

test("FL209 flags an event field the payload does not have", () => {
  const diags = lint({
    "main.js": `// x
on('ble.serverSubscription', (ev) => { if (ev.state === 'subscribed') start(ev.deviceId, ev?.mode); });
on('android.sms.received', ({ from, sender }) => show(from));
on('android.sms.received', onSms);
function onSms(m) { const { body, text } = m; return m['date']; }
const late = (p) => p.when;
barebone.subscribe('android.sms.received', late);
`,
  }, { catalog: shapeCatalog });
  const hits = ofId(diags, "FL209");
  expect(hits.map((d) => d.message.match(/no field "(\w+)"/)[1])).toEqual(["state", "sender", "text", "date", "when"]);
  expect(hits[0]).toMatchObject({ severity: "error", line: 2 });
  expect(hits[0].message).toBe('ble.serverSubscription has no field "state" (its payload is {deviceId, service, characteristic, subscribed, mode})');
});

test("FL209 is silent for documented fields and handlers it cannot see", () => {
  const diags = lint({
    "main.js": `// x
on('android.sms.received', (m) => render(m.from, m.body, m.timestamp, m.hasOwnProperty('x')));
on('android.sms.received', handlers.sms);
el.on('android.sms.received', (e) => e.anything);
on('custom.event', (e) => e.anything);
`,
  }, { catalog: shapeCatalog });
  expect(ofId(diags, "FL209")).toEqual([]);
});

// A website's W3C web app manifest: capabilities live in the `barebone` object, no id or version.
const webManifest = (extra = {}, barebone = {}) =>
  JSON.stringify({
    name: "Clock", short_name: "Clock", start_url: "./", scope: "./", display: "standalone",
    background_color: "#14120f", theme_color: "#14120f", icons: [{ src: "icon.png", sizes: "192x192" }],
    barebone: { capabilities: [{ id: "alarms", reason: "Schedule reminders that fire later" }], ...barebone },
    ...extra,
  });

test("a W3C manifest needs no id or version and allows the standard members", () => {
  const diags = lint({ "manifest.json": webManifest({}, { triggers: [{ type: "boot" }], background: { page: "./bg.html" }, handles: {} }) }, { catalog });
  for (const id of ["FL701", "FL702", "FL703", "FL705", "FL708"]) expect(ofId(diags, id)).toEqual([]);
});

test("a W3C manifest still needs a name or short_name", () => {
  const diags = lint({ "manifest.json": webManifest({ name: undefined, short_name: undefined }) });
  expect(ofId(diags, "FL701").map((d) => d.message)).toEqual(["manifest.json missing name"]);
});

test("a W3C manifest checks barebone.capabilities against the catalog and the reason length", () => {
  const unknown = lint(
    { "manifest.json": webManifest({}, { capabilities: [{ id: "telepathy", reason: "Read the user's mind" }] }) },
    { catalog },
  );
  expect(ofId(unknown, "FL702")[0]).toMatchObject({ message: 'unknown capability "telepathy"' });
  const short = lint({ "manifest.json": webManifest({}, { capabilities: [{ id: "alarms", reason: "Alarms" }] }) });
  expect(ofId(short, "FL708")).toHaveLength(1);
  const long = lint({ "manifest.json": webManifest({}, { capabilities: [{ id: "alarms", reason: "x".repeat(141) }] }) });
  expect(ofId(long, "FL708")).toHaveLength(1);
});

test("a W3C manifest warns about unknown top-level and barebone members", () => {
  const diags = lint({ "manifest.json": webManifest({ network: [] }, { dependencies: {} }) });
  expect(ofId(diags, "FL705").map((d) => d.message).sort()).toEqual([
    'unknown barebone field "dependencies"',
    'unknown manifest field "network"',
  ]);
});

test("FL202/FL203 read the capabilities of a W3C manifest", () => {
  const cat = { capabilities: { alarms: { methods: ["alarms.list"], events: [] }, location: { methods: ["location.watchBackground"], events: [] } } };
  const used = lint(
    { "manifest.json": webManifest(), "main.js": "// clock\nimport { call } from '/_barebone/v1/bridge.js';\ncall('alarms.list');\n" },
    { catalog: cat },
  );
  expect(ofId(used, "FL202")).toEqual([]);
  expect(ofId(used, "FL203")).toEqual([]);
  const geo = lint(
    {
      "manifest.json": webManifest({}, { capabilities: [{ id: "location", reason: "Find the weather where you are" }] }),
      "main.js": "// weather\nnavigator.geolocation.getCurrentPosition(() => {});\n",
    },
    { catalog: cat },
  );
  expect(ofId(geo, "FL203")).toEqual([]);
});

test("a Barebone manifest may carry license and source", () => {
  const diags = lint({
    "manifest.json": JSON.stringify({
      barebone: 1, id: "notes", name: "Notes", version: "1.0.0", start_url: "./index.html",
      license: "MIT", source: "https://example.com/notes.git",
    }),
  });
  expect(ofId(diags, "FL705")).toEqual([]);
});
