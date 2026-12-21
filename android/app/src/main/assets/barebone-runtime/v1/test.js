// Unit tests for app logic, run on demand by the Agent's app_verify (sandboxed frame, stand-in bridge).
// A test file is an ES module named *.test.js:
//   import { test, assert } from '/_barebone/v1/test.js';
//   test('encodes a header', () => assert.bytes(encode(x), '01 02 07'));
// Tests register on import; the runner (test-runner.js) runs them in order. Not loaded by app pages.

export const tests = [];

export function test(name, fn) {
  if (typeof fn !== 'function') throw new Error(`test "${name}" needs a function`);
  tests.push({ name: String(name).slice(0, 120), fn, file: globalThis.__bareboneTestFile || '' });
}

// A short, readable value for failure messages.
function show(v) {
  let s;
  if (v instanceof ArrayBuffer) v = new Uint8Array(v);
  if (ArrayBuffer.isView(v)) s = `${v.constructor.name}(${v.length}) [${Array.from(v.slice(0, 24)).join(',')}${v.length > 24 ? ',…' : ''}]`;
  else if (typeof v === 'string') s = JSON.stringify(v);
  else if (typeof v === 'bigint') s = `${v}n`;
  else {
    try { s = JSON.stringify(v); } catch { s = String(v); }
    if (s === undefined) s = String(v);
  }
  return s.length > 160 ? s.slice(0, 160) + '…' : s;
}

function fail(message) {
  const e = new Error(message);
  e.name = 'AssertionError';
  throw e;
}

function deepEqual(a, b) {
  if (Object.is(a, b)) return true;
  if (typeof a !== 'object' || typeof b !== 'object' || a === null || b === null) return false;
  if (a instanceof ArrayBuffer) a = new Uint8Array(a);
  if (b instanceof ArrayBuffer) b = new Uint8Array(b);
  if (ArrayBuffer.isView(a) || ArrayBuffer.isView(b)) {
    if (!ArrayBuffer.isView(a) || !ArrayBuffer.isView(b) || a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) if (!Object.is(a[i], b[i])) return false;
    return true;
  }
  if (a instanceof Date || b instanceof Date) return a instanceof Date && b instanceof Date && a.getTime() === b.getTime();
  if (Array.isArray(a) !== Array.isArray(b)) return false;
  const ka = Object.keys(a), kb = Object.keys(b);
  if (ka.length !== kb.length) return false;
  return ka.every((k) => Object.prototype.hasOwnProperty.call(b, k) && deepEqual(a[k], b[k]));
}

// Bytes from a Uint8Array, ArrayBuffer, number array or hex string ("01 0a ff", "010aff", "0x01,0x0a").
function toBytes(v) {
  if (typeof v === 'string') {
    const hex = v.replace(/0x/gi, '').replace(/[^0-9a-f]/gi, '');
    if (hex.length % 2) fail(`hex string has an odd number of digits: ${show(v)}`);
    return Uint8Array.from(hex.match(/../g) || [], (h) => parseInt(h, 16));
  }
  if (v instanceof ArrayBuffer) return new Uint8Array(v);
  if (ArrayBuffer.isView(v)) return new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
  if (Array.isArray(v)) return Uint8Array.from(v);
  fail(`not bytes: ${show(v)}`);
}

const hexAt = (b, at) => Array.from(b.slice(Math.max(0, at - 4), at + 8), (x) => x.toString(16).padStart(2, '0')).join(' ');

export function assert(value, message) {
  if (!value) fail(message || `expected a truthy value, got ${show(value)}`);
}

assert.equal = (actual, expected, message) => {
  if (!deepEqual(actual, expected)) fail(`${message ? message + ': ' : ''}expected ${show(expected)}, got ${show(actual)}`);
};

assert.notEqual = (actual, other, message) => {
  if (deepEqual(actual, other)) fail(`${message ? message + ': ' : ''}expected a value other than ${show(other)}`);
};

// Byte-exact compare; on a mismatch names the first differing offset with hex around it from both sides.
assert.bytes = (actual, expected, message) => {
  const a = toBytes(actual), e = toBytes(expected);
  const n = Math.min(a.length, e.length);
  let at = -1;
  for (let i = 0; i < n; i++) if (a[i] !== e[i]) { at = i; break; }
  if (at < 0 && a.length === e.length) return;
  if (at < 0) at = n;
  const pre = message ? message + ': ' : '';
  fail(`${pre}bytes differ at offset ${at} (length ${a.length}, expected ${e.length}); ` +
    `got [${hexAt(a, at)}] expected [${hexAt(e, at)}] (from offset ${Math.max(0, at - 4)})`);
};

assert.throws = (fn, message) => {
  try { fn(); } catch { return; }
  fail(message || 'expected the function to throw');
};

assert.rejects = async (promiseOrFn, message) => {
  try { await (typeof promiseOrFn === 'function' ? promiseOrFn() : promiseOrFn); } catch { return; }
  fail(message || 'expected a rejection');
};
