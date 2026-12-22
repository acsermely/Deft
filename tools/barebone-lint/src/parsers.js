// Parser-backed checks: JS scope and syntax (acorn + eslint-scope), CSS syntax (postcss), HTML end tags (htmlparser2).
// Everything here is browser-safe: the lint bundle runs inside the app's WebView, so no node built-ins.
import * as acorn from "acorn";
import * as eslintScope from "eslint-scope";
import globals from "globals";
import postcssParse from "postcss/lib/parse.js";
import { Tokenizer } from "htmlparser2";

// Barebone's own globals: the launcher defines these on the page before app code runs.
// __barebone* names are runtime-internal and set by the launcher's own scripts.
const BAREBONE_GLOBALS = new Set(["bb", "barebone", "bareboneTool"]);

const KNOWN_GLOBALS = new Set([
  ...Object.keys(globals.builtin),
  ...Object.keys(globals.browser),
  ...Object.keys(globals.es2026 ?? globals.es2025),
]);

const VOID_ELEMENTS = new Set([
  "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
]);

function issue(id, severity, path, line, col, message) {
  return { id, severity, path, line, col, message };
}

function isKnownName(name) {
  return KNOWN_GLOBALS.has(name) || BAREBONE_GLOBALS.has(name) || name.startsWith("__barebone");
}

/** Calls visit(node) for every AST node (iterative, so deep files do not overflow the stack). */
function walk(root, visit) {
  const stack = [root];
  while (stack.length) {
    const node = stack.pop();
    if (!node || typeof node.type !== "string") continue;
    visit(node);
    for (const key of Object.keys(node)) {
      if (key === "loc") continue;
      const value = node[key];
      if (Array.isArray(value)) {
        for (const child of value) if (child && typeof child.type === "string") stack.push(child);
      } else if (value && typeof value.type === "string") {
        stack.push(value);
      }
    }
  }
}

/** Start offsets of identifiers that appear as the operand of typeof; a typeof probe is never a read error. */
function typeofOperands(ast) {
  const found = new Set();
  walk(ast, (node) => {
    if (node.type === "UnaryExpression" && node.operator === "typeof" && node.argument.type === "Identifier") {
      found.add(node.argument.start);
    }
  });
  return found;
}

/**
 * A template literal with no closing backtick swallows code up to the next backtick, so the parser only trips over the
 * template after it, often many lines further down. Says where the open one starts, or '' when that is not the cause.
 */
function openTemplateHint(source, at) {
  const stack = []; // template start tokens, or null for a brace
  let closed = null;
  try {
    for (const t of acorn.tokenizer(source, { ecmaVersion: "latest", sourceType: "module", locations: true })) {
      if (t.start >= at.pos) break;
      if (t.type === acorn.tokTypes.backQuote) {
        const from = stack.at(-1);
        if (from) { stack.pop(); closed = { from: from.loc.start.line, to: t.loc.start.line, end: t.end }; } else stack.push(t);
      } else if (t.type === acorn.tokTypes.braceL || t.type === acorn.tokTypes.dollarBraceL) stack.push(null);
      else if (t.type === acorn.tokTypes.braceR) stack.pop();
    }
  } catch { /* the source ends inside a template or a string: what was read so far decides */ }
  const open = stack.findLast(Boolean);
  if (/^Unterminated template/.test(at.message) && open) return `: the template literal that starts on line ${open.loc.start.line} is never closed`;
  // Text right after a closing backtick is where a template was meant to begin, not end.
  if (!closed || closed.from === closed.to || at.loc.line - closed.to > 1 || !/^\s*[<\w]/.test(source.slice(closed.end))) return "";
  return `. The mistake is higher up: the template literal that starts on line ${closed.from} has no closing backtick of its own, so it runs on to the backtick on line ${closed.to}. Look for a missing backtick between those lines`;
}

/** JS: FL505 undeclared names, FL506 unused imports, FL507 empty catch, FL508 syntax error. */
export function checkJs(path, source, out) {
  let ast;
  try {
    ast = acorn.parse(source, { ecmaVersion: "latest", sourceType: "module", locations: true, ranges: true });
  } catch (err) {
    if (!(err instanceof SyntaxError) || !err.loc) return;
    const reason = err.message.replace(/\s*\(\d+:\d+\)$/, "");
    out.push(issue("FL508", "error", path, err.loc.line, err.loc.column + 1, `JavaScript syntax error: ${reason}${openTemplateHint(source, err)}`));
    return;
  }

  const manager = eslintScope.analyze(ast, { ecmaVersion: 2026, sourceType: "module" });
  const typeofs = typeofOperands(ast);

  // FL505: each undeclared name is reported once, at its first use.
  const reported = new Set();
  const unresolved = [...manager.globalScope.through]
    .map((ref) => ref.identifier)
    .sort((a, b) => a.start - b.start);
  for (const id of unresolved) {
    const name = id.name;
    if (reported.has(name) || isKnownName(name) || typeofs.has(id.start)) continue;
    reported.add(name);
    out.push(issue("FL505", "error", path, id.loc.start.line, id.loc.start.column + 1,
      `"${name}" is not defined (not declared, imported or a browser global)`));
  }

  // FL506: imported bindings with no reference anywhere in the module.
  const moduleScope = manager.scopes.find((scope) => scope.type === "module");
  for (const variable of moduleScope ? moduleScope.variables : []) {
    const importDef = variable.defs.find((def) => def.type === "ImportBinding");
    if (!importDef || variable.references.length > 0) continue;
    const at = importDef.name.loc.start;
    out.push(issue("FL506", "warn", path, at.line, at.column + 1, `"${variable.name}" is imported but never used`));
  }

  // FL507: a catch block with no statements and no comment inside it.
  walk(ast, (node) => {
    if (node.type !== "TryStatement" || !node.handler) return;
    const body = node.handler.body;
    if (body.body.length > 0) return;
    if (!/^\s*$/.test(source.slice(body.start + 1, body.end - 1))) return;
    const at = node.handler.loc.start;
    out.push(issue("FL507", "warn", path, at.line, at.column + 1, "empty catch block; handle the error or comment why it is ignored"));
  });
}

/** CSS: FL509 when postcss cannot parse the stylesheet. */
export function checkCss(path, source, out) {
  try {
    postcssParse(source);
  } catch (err) {
    if (!err || err.name !== "CssSyntaxError") return;
    out.push(issue("FL509", "error", path, err.line ?? 1, err.column ?? 1, `CSS syntax error: ${err.reason}`));
  }
}

/** HTML: FL510 for an end tag with no open element of that name (the tree parser drops these silently). */
export function checkHtml(path, source, out) {
  const stack = [];
  const nameAt = (start, end) => source.slice(start, end).toLowerCase();
  const lineCol = (index) => {
    const before = source.slice(0, index);
    const line = before.split("\n").length;
    return { line, col: index - before.lastIndexOf("\n") };
  };
  // The tokenizer needs every callback present; only tags matter here.
  const noop = () => {};
  const tokenizer = new Tokenizer({ xmlMode: false, decodeEntities: true }, {
    onattribdata: noop, onattribentity: noop, onattribend: noop, onattribname: noop, oncdata: noop,
    oncomment: noop, ondeclaration: noop, onend: noop, onopentagend: noop, onprocessinginstruction: noop,
    onselfclosingtag: noop, ontext: noop, ontextentity: noop,
    onopentagname(start, end) {
      const name = nameAt(start, end);
      if (!VOID_ELEMENTS.has(name)) stack.push(name);
    },
    onclosetag(start, end) {
      const name = nameAt(start, end);
      const index = stack.lastIndexOf(name);
      if (index !== -1) {
        stack.length = index;
        return;
      }
      const at = lineCol(Math.max(0, start - 2));
      out.push(issue("FL510", "warn", path, at.line, at.col, `end tag </${name}> has no matching open element`));
    },
  });
  tokenizer.write(source);
  tokenizer.end();
}
