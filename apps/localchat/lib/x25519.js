// X25519 — vendored from @noble/curves v1.9.7 `abstract/montgomery.js` (MIT,
// (c) 2022 Paul Miller) with its two helper imports (utils/modular) inlined,
// so no CDN dependency is needed for the Noise handshake's DH.
// Only the x25519-relevant paths are kept; API matches noble's x25519:
//   getPublicKey(priv) / getSharedSecret(priv, pub) -> 32-byte Uint8Array

const P = 2n ** 255n - 19n;
const _0n = 0n, _1n = 1n, _2n = 2n;

// from curves abstract/modular.js
const mod = (a, b = P) => {
  const r = a % b;
  return r >= 0n ? r : b + r;
};

// minimal subset of curves abstract/utils.js
const assertBytes = (b, len) => {
  if (!(b instanceof Uint8Array)) throw new Error('expected Uint8Array');
  if (len !== undefined && b.length !== len) throw new Error(`expected Uint8Array of length ${len}, got ${b.length}`);
  return b;
};
const bytesToNumberLE = (b) => {
  assertBytes(b);
  let hex = '';
  for (let i = b.length - 1; i >= 0; i--) hex += b[i].toString(16).padStart(2, '0');
  return hex === '' ? _0n : BigInt('0x' + hex);
};
const numberToBytesBE = (n, len) => {
  const hex = n.toString(16).padStart(len * 2, '0');
  const out = new Uint8Array(len);
  for (let i = 0; i < len; i++) out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  return out;
};
const numberToBytesLE = (n, len) => numberToBytesBE(n, len).reverse();
const ensureBytes = (hex, expectedLength) => {
  const res = typeof hex === 'string'
    ? Uint8Array.from(hex.match(/.{1,2}/g) || [], (h) => parseInt(h, 16))
    : Uint8Array.from(hex);
  if (typeof expectedLength === 'number' && res.length !== expectedLength)
    throw new Error(`expected ${expectedLength} bytes, got ${res.length}`);
  return res;
};
const aInRange = (title, n, min, max) => {
  if (!(typeof n === 'bigint' && typeof min === 'bigint' && typeof max === 'bigint' && min <= n && n < max))
    throw new Error(`expected valid ${title}: ${min} <= n < ${max}, got ${n}`);
};
const randomBytes = (len) => crypto.getRandomValues(new Uint8Array(len));

// x25519 params (RFC 7748), same as noble-curves
const Gu = 9n;
const a24 = 121665n;
const minScalar = _2n ** 254n;
const maxAdded = 8n * _2n ** 251n - _1n;
const maxScalar = minScalar + maxAdded + _1n;

// x^(p-2) mod p, square-and-multiply
const powPminus2 = (x) => {
  let r = 1n, b = mod(x), e = P - _2n;
  while (e > 0n) {
    if (e & _1n) r = mod(r * b);
    b = mod(b * b);
    e >>= _1n;
  }
  return r;
};

const adjustScalarBytes = (b) => {
  b[0] &= 248;
  b[31] &= 127;
  b[31] |= 64;
  return b;
};

const GuBytes = numberToBytesLE(mod(Gu), 32);

function encodeU(u) { return numberToBytesLE(mod(u), 32); }
function decodeU(u) {
  const _u = ensureBytes(u, 32);
  _u[31] &= 127; // RFC 7748: mask high bit for x25519
  return mod(bytesToNumberLE(_u));
}
function decodeScalar(s) {
  return bytesToNumberLE(adjustScalarBytes(ensureBytes(s, 32)));
}

// cswap from RFC 7748
function cswap(swap, x_2, x_3) {
  const dummy = mod(swap * (x_2 - x_3));
  x_2 = mod(x_2 - dummy);
  x_3 = mod(x_3 + dummy);
  return { x_2, x_3 };
}

// Montgomery x-only ladder, verbatim from noble-curves
function montgomeryLadder(u, scalar) {
  aInRange('u', u, _0n, P);
  aInRange('scalar', scalar, minScalar, maxScalar);
  const k = scalar;
  const x_1 = u;
  let x_2 = _1n, z_2 = _0n, x_3 = u, z_3 = _1n, swap = _0n;
  for (let t = 254n; t >= _0n; t--) {
    const k_t = (k >> t) & _1n;
    swap ^= k_t;
    ({ x_2, x_3 } = cswap(swap, x_2, x_3));
    ({ x_2: z_2, x_3: z_3 } = cswap(swap, z_2, z_3));
    swap = k_t;
    const A = x_2 + z_2;
    const AA = mod(A * A);
    const B = x_2 - z_2;
    const BB = mod(B * B);
    const E = AA - BB;
    const C = x_3 + z_3;
    const D = x_3 - z_3;
    const DA = mod(D * A);
    const CB = mod(C * B);
    const dacb = DA + CB;
    const da_cb = DA - CB;
    x_3 = mod(dacb * dacb);
    z_3 = mod(x_1 * mod(da_cb * da_cb));
    x_2 = mod(AA * BB);
    z_2 = mod(E * (AA + mod(a24 * E)));
  }
  ({ x_2, x_3 } = cswap(swap, x_2, x_3));
  ({ x_2: z_2, x_3: z_3 } = cswap(swap, z_2, z_3));
  const z2 = powPminus2(z_2);
  return mod(x_2 * z2);
}

function scalarMult(scalar, u) {
  const pu = montgomeryLadder(decodeU(u), decodeScalar(scalar));
  if (pu === _0n) throw new Error('invalid private or public key received');
  return encodeU(pu);
}

export const x25519 = {
  getPublicKey: (secretKey) => scalarMult(secretKey, GuBytes),
  getSharedSecret: (secretKey, publicKey) => scalarMult(secretKey, publicKey),
  scalarMult,
  randomPrivateKey: () => randomBytes(32),
};
