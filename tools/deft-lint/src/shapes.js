/**
 * FL208 / FL209: bridge calls and event handlers checked against the shapes in bridge-catalog.json
 * (`methods.<name>.args`, `events.<name>`). The bridge rejects an unknown argument at run time
 * (BridgeArgs.validate) and an event payload has only its listed fields, so a key the shape does not
 * have is always a bug: before these rules an invented name (`bleWrite {response}`, `ev.state`) failed
 * without a word.
 *
 * Only literal shapes are checked: an object literal passed straight to call()/invoke(), and the first
 * parameter of an inline or same-file handler passed to on()/subscribe(). Anything else is left alone.
 */

const OBJECT_PROTO = new Set(["hasOwnProperty", "toString", "valueOf", "constructor", "propertyIsEnumerable", "isPrototypeOf", "toLocaleString"]);

function issue(id, severity, path, line, col, message) {
  return { id, severity, path, line, col, message };
}

function isPunct(t, v) {
  return !!t && t.type === "punct" && t.value === v;
}

/** Index of the bracket that closes the one at [open] ({ or ( or [). */
function closing(tokens, open) {
  const o = tokens[open].value;
  const c = o === "{" ? "}" : o === "(" ? ")" : "]";
  let depth = 0;
  for (let j = open; j < tokens.length; j++) {
    const t = tokens[j];
    if (t.type !== "punct") continue;
    if (t.value === o) depth++;
    else if (t.value === c && --depth === 0) return j;
  }
  return tokens.length - 1;
}

/** Top-level keys of the object literal whose `{` is at [open]: [{ name, index }]. Spread and computed keys are skipped. */
function literalKeys(tokens, open) {
  const end = closing(tokens, open);
  const keys = [];
  let j = open + 1;
  while (j < end) {
    const t = tokens[j];
    if (isPunct(t, ".") && isPunct(tokens[j + 1], ".") && isPunct(tokens[j + 2], ".")) {
      j = skipValue(tokens, j + 3, end);
      continue;
    }
    if (isPunct(t, "[")) {
      j = skipValue(tokens, j, end);
      continue;
    }
    if ((t.type === "ident" || (t.type === "string" && !t.tmpl) || t.type === "number")) {
      let k = t;
      // `async x()`, `get x()`: the key is the next name.
      if (t.type === "ident" && (t.value === "async" || t.value === "get" || t.value === "set") &&
        tokens[j + 1] && (tokens[j + 1].type === "ident" || tokens[j + 1].type === "string")) k = tokens[++j];
      const next = tokens[j + 1];
      if (isPunct(next, ":") || isPunct(next, ",") || isPunct(next, "(") || isPunct(next, "}") || j + 1 === end) {
        keys.push({ name: k.value, index: k.index });
      }
    }
    j = skipValue(tokens, j, end);
  }
  return keys;
}

/** From [j], past the current property to just after its top-level comma (or to [end]). */
function skipValue(tokens, j, end) {
  for (; j < end; j++) {
    const t = tokens[j];
    if (isPunct(t, "{") || isPunct(t, "(") || isPunct(t, "[")) {
      j = closing(tokens, j);
      continue;
    }
    if (isPunct(t, ",")) return j + 1;
  }
  return end;
}

/** Names bound by a destructuring pattern `{a, b: c, ...rest}` at [open]: the property names read. */
function patternKeys(tokens, open) {
  return literalKeys(tokens, open);
}

function list(names) {
  return names.length ? names.join(", ") : "none";
}

/** `call('m', {...})`, `invoke('m', {...})`, `deftBridge.invoke('m', {...})`. */
function checkCall(path, tokens, i, at, methods, out) {
  const t = tokens[i];
  if (t.value !== "call" && t.value !== "invoke") return;
  if (!isPunct(tokens[i + 1], "(")) return;
  const prev = tokens[i - 1];
  if (prev && prev.type === "ident" && prev.value === "function") return;
  const name = tokens[i + 2];
  if (!name || name.type !== "string" || name.tmpl) return;
  const spec = methods[name.value];
  if (!spec || !spec.args) return;
  if (!isPunct(tokens[i + 3], ",") || !isPunct(tokens[i + 4], "{")) return;
  const accepted = Object.keys(spec.args);
  for (const key of literalKeys(tokens, i + 4)) {
    if (accepted.includes(key.name)) continue;
    const pos = at(key.index);
    out.push(issue("FL208", "error", path, pos.line, pos.col,
      `${name.value} has no argument "${key.name}" (it takes ${list(accepted)}); the bridge rejects it with invalid_args`));
  }
}

/** The first parameter of the function starting at [j]: { name } or { pattern: open index }, plus the body range. */
function functionAt(tokens, j, limit) {
  let k = j;
  if (tokens[k] && tokens[k].type === "ident" && tokens[k].value === "async") k++;
  if (tokens[k] && tokens[k].type === "ident" && tokens[k].value === "function") {
    k++;
    if (tokens[k] && tokens[k].type === "ident") k++;
    if (!isPunct(tokens[k], "(")) return null;
    const close = closing(tokens, k);
    const param = firstParam(tokens, k + 1, close);
    if (!isPunct(tokens[close + 1], "{")) return null;
    return { param, from: close + 2, to: closing(tokens, close + 1) };
  }
  // `p => ...` or `(p) => ...`
  let param = null;
  let arrow = -1;
  if (tokens[k] && tokens[k].type === "ident" && isPunct(tokens[k + 1], "=") && isPunct(tokens[k + 2], ">")) {
    param = { name: tokens[k].value };
    arrow = k + 1;
  } else if (isPunct(tokens[k], "(")) {
    const close = closing(tokens, k);
    if (!isPunct(tokens[close + 1], "=") || !isPunct(tokens[close + 2], ">")) return null;
    param = firstParam(tokens, k + 1, close);
    arrow = close + 1;
  } else {
    return null;
  }
  const bodyStart = arrow + 2;
  if (isPunct(tokens[bodyStart], "{")) return { param, from: bodyStart + 1, to: closing(tokens, bodyStart) };
  return { param, from: bodyStart, to: limit };
}

function firstParam(tokens, from, to) {
  if (from >= to) return null;
  const t = tokens[from];
  if (t.type === "ident") return { name: t.value };
  if (isPunct(t, "{")) return { pattern: from };
  return null;
}

/** `function name(p) {...}`, `const name = (p) => ...`, `const name = function (p) {...}` in this file. */
function namedFunction(tokens, name) {
  for (let j = 0; j < tokens.length; j++) {
    const t = tokens[j];
    if (t.type !== "ident" || t.value !== name) continue;
    const prev = tokens[j - 1];
    if (prev && prev.type === "ident" && prev.value === "function") {
      return functionAt(tokens, j - 1, tokens.length);
    }
    if (prev && prev.type === "ident" && (prev.value === "const" || prev.value === "let" || prev.value === "var") && isPunct(tokens[j + 1], "=")) {
      const fn = functionAt(tokens, j + 2, tokens.length);
      if (fn) {
        // An expression body runs to the end of the statement.
        if (!isPunct(tokens[fn.from - 1], "{")) {
          let e = fn.from;
          let depth = 0;
          for (; e < tokens.length; e++) {
            const x = tokens[e];
            if (isPunct(x, "(") || isPunct(x, "{") || isPunct(x, "[")) depth++;
            else if (isPunct(x, ")") || isPunct(x, "}") || isPunct(x, "]")) { if (depth-- === 0) break; }
            else if (depth === 0 && isPunct(x, ";")) break;
          }
          fn.to = e;
        }
        return fn;
      }
    }
  }
  return null;
}

/** Field reads of [param] inside tokens [from, to): `p.x`, `p?.x`, `p['x']`, `const {x} = p`. */
function fieldReads(tokens, param, from, to) {
  const reads = [];
  for (let j = from; j < to; j++) {
    const t = tokens[j];
    if (t.type !== "ident" || t.value !== param) continue;
    const prev = tokens[j - 1];
    if (isPunct(prev, ".")) continue;
    let k = j + 1;
    if (isPunct(tokens[k], "?") && isPunct(tokens[k + 1], ".")) k++;
    if (isPunct(tokens[k], ".") && tokens[k + 1] && tokens[k + 1].type === "ident") {
      reads.push({ name: tokens[k + 1].value, index: tokens[k + 1].index });
    } else if (isPunct(tokens[k], "[") && tokens[k + 1] && tokens[k + 1].type === "string" && !tokens[k + 1].tmpl && isPunct(tokens[k + 2], "]")) {
      reads.push({ name: tokens[k + 1].value, index: tokens[k + 1].index });
    } else if (isPunct(prev, "=") && !isPunct(tokens[j - 2], "=") && !isPunct(tokens[j - 2], "!") && isPunct(tokens[j - 2], "}")) {
      // `const { a, b } = p`: find the pattern's `{`.
      let depth = 0;
      for (let b = j - 2; b >= from; b--) {
        if (isPunct(tokens[b], "}")) depth++;
        else if (isPunct(tokens[b], "{") && --depth === 0) {
          reads.push(...patternKeys(tokens, b));
          break;
        }
      }
    }
  }
  return reads;
}

/** `on('ev', handler)`, `subscribe('ev', handler)`, `deftBridge.subscribe('ev', handler)`. */
function checkHandler(path, tokens, i, at, events, out) {
  const t = tokens[i];
  if (t.value !== "on" && t.value !== "subscribe") return;
  if (!isPunct(tokens[i + 1], "(")) return;
  const prev = tokens[i - 1];
  if (prev && prev.type === "ident" && prev.value === "function") return;
  if (t.value === "on" && isPunct(prev, ".")) return;
  const name = tokens[i + 2];
  if (!name || name.type !== "string" || name.tmpl) return;
  // bridge-catalog.json: events.<name> = {payload: {field: type}, platforms: {android: true}}.
  const entry = events[name.value];
  const fields = entry && entry.payload;
  if (!fields || typeof fields !== "object") return;
  if (!isPunct(tokens[i + 3], ",")) return;
  const callEnd = closing(tokens, i + 1);
  let fn = functionAt(tokens, i + 4, callEnd);
  if (!fn && tokens[i + 4] && tokens[i + 4].type === "ident" && isPunct(tokens[i + 5], ")")) {
    fn = namedFunction(tokens, tokens[i + 4].value);
  }
  if (!fn || !fn.param) return;
  const known = Object.keys(fields);
  const reads = fn.param.pattern !== undefined
    ? patternKeys(tokens, fn.param.pattern)
    : fieldReads(tokens, fn.param.name, fn.from, fn.to);
  const seen = new Set();
  for (const read of reads) {
    if (known.includes(read.name) || OBJECT_PROTO.has(read.name) || seen.has(read.index)) continue;
    seen.add(read.index);
    const pos = at(read.index);
    out.push(issue("FL209", "error", path, pos.line, pos.col,
      `${name.value} has no field "${read.name}" (its payload is {${known.join(", ")}})`));
  }
}

/**
 * @param {Record<string, string>} files
 * @param {object | undefined} catalog bridge-catalog.json
 * @param {(source: string) => object[]} tokenize
 * @param {(source: string) => (index: number) => {line: number, col: number}} locate
 */
export function flagShapes(files, catalog, out, tokenize, locate) {
  const methods = catalog && catalog.methods;
  const events = catalog && catalog.events;
  if (!methods && !events) return;
  for (const path of Object.keys(files)) {
    if (!path.toLowerCase().endsWith(".js") || typeof files[path] !== "string") continue;
    const source = files[path];
    const tokens = tokenize(source);
    const at = locate(source);
    for (let i = 0; i < tokens.length; i++) {
      if (tokens[i].type !== "ident") continue;
      if (methods) checkCall(path, tokens, i, at, methods, out);
      if (events) checkHandler(path, tokens, i, at, events, out);
    }
  }
}
