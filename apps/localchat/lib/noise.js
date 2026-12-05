// bitchat Noise implementation, ported from NoiseProtocol.swift (public domain).
// XX pattern, X25519, ChaCha20-Poly1305, SHA-256, bitchat's chained-HMAC HKDF.
// Crypto: lib/crypto.js wraps the CDN builds.

import { chacha20poly1305, ed, x25519 } from './crypto.js';
export const PROTOCOL_NAME = 'Noise_XX_25519_ChaChaPoly_SHA256';

const concat = (...a) => {
  const len = a.reduce((n, x) => n + x.length, 0);
  const out = new Uint8Array(len);
  let o = 0;
  for (const x of a) { out.set(x, o); o += x.length; }
  return out;
};

// noble-ed25519 v2 requires a SHA-512 implementation to be injected; we use
// WebCrypto's async digest (we only call the async ed25519 APIs).
let sha512Ready = false;
export async function initCrypto() {
  if (sha512Ready) return;
  if (ed.etc && !ed.etc.sha512Async) {
    ed.etc.sha512Async = async (msg) => new Uint8Array(await crypto.subtle.digest('SHA-512', msg));
  }
  sha512Ready = true;
}

const enc = new TextEncoder();

// bitchat's HKDF: outputs N HMAC-SHA256 blocks chained from tempKey (not RFC 5869).
async function hmac256(key, msg) {
  const k = await crypto.subtle.importKey('raw', key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', k, msg));
}

async function hkdfN(chainingKey, ikm, numOutputs) {
  const tempKey = await hmac256(chainingKey, ikm);
  const outputs = [];
  let current = new Uint8Array(0);
  for (let i = 1; i <= numOutputs; i++) {
    current = await hmac256(tempKey, concat(current, new Uint8Array([i])));
    outputs.push(current);
  }
  return outputs;
}

async function sha256(data) {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', data));
}

function makeNonce(v) {
  // 12-byte Noise ChaChaPoly nonce: 4 zero bytes + 8-byte LE counter
  const n = new Uint8Array(12);
  const dv = new DataView(n.buffer);
  dv.setUint32(4, v >>> 0, true);
  dv.setUint32(8, Math.floor(v / 2 ** 32) >>> 0, true);
  return n;
}

// ---- CipherState ----
// iOS NoiseSession uses getTransportCiphers(useExtractedNonce: true):
// transport messages carry a 4-byte big-endian nonce prefix and the receive
// side validates with a sliding replay window (1024).
export class CipherState {
  constructor(useExtractedNonce = false) {
    this.key = null; this.nonce = 0;
    this.xn = useExtractedNonce;
    this.highest = 0; this.seen = new Set();
  }
  initializeKey(key) { this.key = key; this.nonce = 0; this.highest = 0; this.seen.clear(); }
  hasKey() { return this.key !== null; }
  _valid(n) {
    if (n <= this.highest && (n <= this.highest - 1024 || this.seen.has(n))) return false;
    return true;
  }
  _mark(n) {
    if (n > this.highest) {
      this.highest = n;
      if (this.seen.size > 4096) this.seen.clear();
    }
    this.seen.add(n);
  }
  encrypt(plaintext, ad = new Uint8Array(0)) {
    if (!this.key) return plaintext;
    if (this.nonce >= 2 ** 32 - 1) throw new Error('nonceExceeded');
    const ct = chacha20poly1305(this.key, makeNonce(this.nonce), ad).encrypt(plaintext);
    const n = this.nonce; this.nonce += 1;
    if (!this.xn) return ct;
    const out = new Uint8Array(4 + ct.length);
    new DataView(out.buffer).setUint32(0, n, false);
    out.set(ct, 4);
    return out;
  }
  decrypt(ct, ad = new Uint8Array(0)) {
    if (!this.key) return ct;
    let n = this.nonce, body = ct;
    if (this.xn) {
      if (ct.length < 4 + 16) throw new Error('invalidCiphertext');
      n = new DataView(ct.buffer, ct.byteOffset, ct.byteLength).getUint32(0, false);
      body = ct.slice(4);
      if (!this._valid(n)) throw new Error('replayDetected');
    }
    if (body.length < 16) throw new Error('invalidCiphertext');
    const pt = chacha20poly1305(this.key, makeNonce(this.xn ? n : this.nonce), ad).decrypt(body);
    if (this.xn) this._mark(n); else this.nonce += 1;
    return pt;
  }
}

// ---- SymmetricState ----
export class SymmetricState {
  constructor(protocolName = PROTOCOL_NAME) {
    const name = enc.encode(protocolName);
    this._name = name; this._init = false;
    this.hash = null; this.ck = null;
    this.cs = new CipherState();
    this.pname = protocolName;
  }
  async _setup() {
    if (this._init) return;
    const name = this._name;
    const h0 = name.length <= 32 ? concat(name, new Uint8Array(32 - name.length)) : await sha256(name);
    this.hash = h0; this.ck = h0.slice();
    this._init = true;
  }
  async mixKey(ikm) {
    await this._setup();
    const out = await hkdfN(this.ck, ikm, 2);
    this.ck = out[0];
    this.cs.initializeKey(out[1]);
  }
  async mixHash(data) {
    await this._setup();
    this.hash = await sha256(concat(this.hash, data));
  }
  hasKey() { return this.cs.hasKey(); }
  async encryptAndHash(pt) {
    await this._setup();
    const out = this.cs.hasKey() ? this.cs.encrypt(pt, this.hash) : pt;
    await this.mixHash(out);
    return out;
  }
  async decryptAndHash(ct) {
    await this._setup();
    const out = this.cs.hasKey() ? this.cs.decrypt(ct, this.hash) : ct;
    await this.mixHash(ct);
    return out;
  }
  getHandshakeHash() { return this.hash; }
  async split() {
    const out = await hkdfN(this.ck, new Uint8Array(0), 2);
    const c1 = new CipherState(true); c1.initializeKey(out[0]);
    const c2 = new CipherState(true); c2.initializeKey(out[1]);
    return [c1, c2];
  }
}

// XX message patterns: -> e, <- e, ee, s, es, -> s, se
const PATTERNS = [['e'], ['e', 'ee', 's', 'es'], ['s', 'se']];

// ---- HandshakeState (async: X25519 + WebCrypto hashes) ----
export class HandshakeState {
  constructor(role, staticPriv, prologue = new Uint8Array(0)) {
    this.role = role; // 'initiator' | 'responder'
    this.sPriv = staticPriv;
    this.ss = new SymmetricState();
    this.prologue = prologue;
    this.pattern = 0;
    this.re = null; this.rs = null;
    this.ePriv = null;
    this._started = false;
  }
  async start() {
    // mix prologue once, generate static public
    await this.ss.mixHash(this.prologue);
    this.sPub = x25519.getPublicKey(this.sPriv);
    this._started = true;
  }
  async writeMessage(payload = new Uint8Array(0)) {
    if (!this._started) await this.start();
    if (this.pattern >= PATTERNS.length) throw new Error('handshakeComplete');
    const parts = [];
    for (const tok of PATTERNS[this.pattern]) {
      if (tok === 'e') {
        // test hook: predetermined ephemeral (mirrors NoiseProtocol.swift's
        // predeterminedEphemeralKey, used by NoiseTestVectors.json)
        if (this._testEphemeral) { this.ePriv = this._testEphemeral; this._testEphemeral = null; }
        else this.ePriv = x25519.randomPrivateKey();
        const e = x25519.getPublicKey(this.ePriv);
        parts.push(e);
        await this.ss.mixHash(e);
      } else if (tok === 's') {
        parts.push(await this.ss.encryptAndHash(this.sPub));
      } else if (tok === 'ee') {
        await this.ss.mixKey(x25519Shared(this.ePriv, this.re));
      } else if (tok === 'es') {
        const shared = this.role === 'initiator'
          ? x25519Shared(this.ePriv, this.rs)
          : x25519Shared(this.sPriv, this.re);
        await this.ss.mixKey(shared);
      } else if (tok === 'se') {
        const shared = this.role === 'initiator'
          ? x25519Shared(this.sPriv, this.re)
          : x25519Shared(this.ePriv, this.rs);
        await this.ss.mixKey(shared);
      }
    }
    parts.push(await this.ss.encryptAndHash(payload));
    this.pattern++;
    return concat(...parts);
  }
  async readMessage(msg) {
    if (!this._started) await this.start();
    if (this.pattern >= PATTERNS.length) throw new Error('handshakeComplete');
    let o = 0;
    for (const tok of PATTERNS[this.pattern]) {
      if (tok === 'e') {
        if (msg.length < o + 32) throw new Error('invalidMessage');
        this.re = msg.slice(o, o + 32); o += 32;
        await this.ss.mixHash(this.re);
      } else if (tok === 's') {
        const len = this.ss.hasKey() ? 48 : 32;
        if (msg.length < o + len) throw new Error('invalidMessage');
        const data = msg.slice(o, o + len); o += len;
        this.rs = await this.ss.decryptAndHash(data);
      } else if (tok === 'ee') {
        await this.ss.mixKey(x25519Shared(this.ePriv, this.re));
      } else if (tok === 'es') {
        const shared = this.role === 'initiator'
          ? x25519Shared(this.ePriv, this.rs)
          : x25519Shared(this.sPriv, this.re);
        await this.ss.mixKey(shared);
      } else if (tok === 'se') {
        const shared = this.role === 'initiator'
          ? x25519Shared(this.sPriv, this.re)
          : x25519Shared(this.ePriv, this.rs);
        await this.ss.mixKey(shared);
      }
    }
    const payload = await this.ss.decryptAndHash(msg.slice(o));
    this.pattern++;
    return payload;
  }
  isComplete() { return this.pattern >= PATTERNS.length; }
  remoteStatic() { return this.rs; }
  // returns {send, receive, handshakeHash}; initiator sends with c1
  async transportCiphers() {
    const hash = this.ss.getHandshakeHash();
    const [c1, c2] = await this.ss.split();
    return this.role === 'initiator'
      ? { send: c1, receive: c2, handshakeHash: hash }
      : { send: c2, receive: c1, handshakeHash: hash };
  }
}

function x25519Shared(priv, pub) {
  return x25519.getSharedSecret(priv, pub);
}
