// bitchat packet codec — binary wire format, compatible with the real
// bitchat iOS/Android clients (verified against App Store iPhone captures).
// Header: version(1) type(1) ttl(1) timestamp(8be) flags(1) payloadLen(2be)
// senderId(8) [recipientId(8) if flag 0x01] payload [signature(64) if flag 0x02].
// iOS signing: the signature covers the packet without the signature, with the
// TTL byte set to 0 (kept in place), the 0x02 flag cleared, and the result
// PKCS#7-padded to the next 256-byte block. The signature goes after the
// UNPADDED packet on the wire.
// Payloads ≥100 bytes get DEFLATE-compressed with the original size prepended
// (2-byte BE), and PKCS#7 padding to 256/512/1024/2048 blocks like the original.
// Crypto: @noble/ed25519 (async sign/verify).

import { ed } from './crypto.js';

export const PACKET_VERSION = 1;
export const MAX_TTL = 7;

// packet types — EXACT values from the original clients (BinaryProtocol.kt).
// Our old numbering (1..10) was invented and matched nothing on the wire.
export const T = {
  ANNOUNCE: 0x01, MESSAGE: 0x02, LEAVE: 0x03, NOISE_HANDSHAKE: 0x10,
  NOISE_ENCRYPTED: 0x11, FRAGMENT: 0x20, REQUEST_SYNC: 0x21,
  FILE_TRANSFER: 0x22, VOICE_FRAME: 0x29,
};

// Noise payload sub-types — EXACT values from NoisePayloadType.
export const PT = {
  PRIVATE_MESSAGE: 0x01, PUBLIC_MESSAGE: 0x01, READ_RECEIPT: 0x02, DELIVERED: 0x03,
  VERIFY_CHALLENGE: 0x10, VERIFY_RESPONSE: 0x11, PRIVATE_FILE: 0x20,
  AUTHENTICATED_PEER_STATE: 0x21,
};

const FLAG_HAS_RECIPIENT = 0x01;
const FLAG_HAS_SIGNATURE = 0x02;
const FLAG_IS_COMPRESSED = 0x04;

const T_NOISE_HANDSHAKE = 0x10, T_NOISE_ENCRYPTED = 0x11;

const COMPRESSION_THRESHOLD = 100; // bytes (Protocol.COMPRESSION_THRESHOLD_BYTES)
const PAD_BLOCKS = [256, 512, 1024, 2048];

const concat = (...a) => {
  const len = a.reduce((n, x) => n + x.length, 0);
  const out = new Uint8Array(len);
  let o = 0;
  for (const x of a) { out.set(x, o); o += x.length; }
  return out;
};
const utf8 = s => new TextEncoder().encode(s);
const deutf8 = b => new TextDecoder().decode(b);
const b64 = buf => btoa(String.fromCharCode(...new Uint8Array(buf)));
const unB64 = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));

// DEFLATE compression helpers, shared with the original clients' zlib streams
const deflateRaw = (data) => {
  // CompressionStream('deflate') emits a zlib stream, same as the clients'
  // Deflater with zlib wrapping.
  return new Response(new Blob([data]).stream().pipeThrough(new CompressionStream('deflate'))).arrayBuffer();
};
const inflateRaw = (data) =>
  new Response(new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate'))).arrayBuffer();

function optimalBlockSize(size) {
  const total = size + 16; // encryption overhead reserve, same as iOS/Android
  for (const b of PAD_BLOCKS) if (total <= b) return b;
  return size;
}

export function encodePacket(type, payload, opts = {}) {
  const {
    ttl = MAX_TTL, senderId, recipientId = null,
    timestamp = Date.now(),
    compressed = false, origLen = 0,
  } = opts;
  let p = payload instanceof Uint8Array ? payload : utf8(payload);
  let body = p;
  if (compressed) body = concat(new Uint8Array([origLen >> 8, origLen & 0xFF]), p);
  const recipientBytes = recipientId ? 8 : 0;
  const head = 1 + 1 + 1 + 8 + 1 + 2 + 8 + recipientBytes;
  const unpadded = head + body.length;
  // Whitepaper §4.1: ONLY noiseEncrypted and noiseHandshake frames are
  // padded to 256/512/1024/2048 buckets; every other type goes out at its
  // natural length.
  const isNoise = type === T_NOISE_HANDSHAKE || type === T_NOISE_ENCRYPTED;
  const block = isNoise ? optimalBlockSize(unpadded) : unpadded;
  const padNeeded = block - unpadded;
  const total = (isNoise && padNeeded >= 1 && padNeeded <= 255) ? block : unpadded;
  const out = new Uint8Array(total);
  const dv = new DataView(out.buffer);
  let o = 0;
  out[o++] = PACKET_VERSION;
  out[o++] = type;
  out[o++] = ttl;
  dv.setBigUint64(o, BigInt(timestamp), false); o += 8;
  out[o++] = (recipientId ? FLAG_HAS_RECIPIENT : 0) | (compressed ? FLAG_IS_COMPRESSED : 0);
  dv.setUint16(o, body.length, false); o += 2;
  out.set(senderId, o); o += 8;
  if (recipientId) { out.set(recipientId, o); o += 8; }
  out.set(body, o); o += body.length;
  // PKCS#7-style padding: every pad byte equals the pad length
  if (total > o) out.fill(total - o, o, total);
  return out;
}

// async variant that DEFLATE-compresses large payloads like the original
// (only when the compressed form is actually smaller).
export async function encodePacketAsync(type, payload, opts = {}) {
  let p = payload instanceof Uint8Array ? payload : utf8(payload);
  if (p.length >= COMPRESSION_THRESHOLD) {
    try {
      const comp = new Uint8Array(await deflateRaw(p));
      if (comp.length + 2 < p.length) {
        return encodePacket(type, comp, { ...opts, compressed: true, origLen: p.length });
      }
    } catch { /* fall back to uncompressed */ }
  }
  return encodePacket(type, p, opts);
}

export async function signPacket(frame, privKey) {
  // iOS signing (verified against App Store captures): sign the packet
  // WITHOUT the signature, with the TTL byte set to 0 (kept in place) and
  // the 0x02 signature flag cleared, then PKCS#7-pad the signed region to
  // the next 256-byte block. The 64-byte signature goes after the UNPADDED
  // packet on the wire.
  const out = frame.slice();
  out[11] |= FLAG_HAS_SIGNATURE;
  let signed = out.slice();
  signed[2] = 0;            // ttl -> 0, byte kept in place
  signed[11] &= ~FLAG_HAS_SIGNATURE & 0xFF;
  const padLen = 256 - (signed.length % 256);
  const padded = new Uint8Array(signed.length + padLen);
  padded.set(signed);
  padded.fill(padLen, signed.length); // every pad byte equals the pad length
  const sig = await ed.signAsync(padded, privKey);
  return concat(out, sig);  // signature after the UNPADDED packet
}

export function decodePacket(bytes) {
  if (bytes.length < 21) return null;
  // flags byte sits at index 11 (ver, type, ttl, ts[8], flags)
  let b = bytes, sig = null;
  if (bytes[11] & FLAG_HAS_SIGNATURE) {
    if (bytes.length < 64 + 21) return null;
    sig = bytes.slice(bytes.length - 64);
    b = bytes.slice(0, bytes.length - 64);
  }
  // try unpadded first, then strip trailing PKCS#7 padding like the original
  const direct = _decode(b);
  const pkt = direct || _stripPad(b);
  if (!pkt) return null;
  pkt.sig = sig;
  pkt._frame = bytes;
  return pkt;
}

function _stripPad(b) {
  if (!b.length) return null;
  const padLen = b[b.length - 1];
  if (padLen <= 0 || padLen > b.length) return null;
  for (let i = b.length - padLen; i < b.length; i++) if (b[i] !== padLen) return null;
  return _decode(b.slice(0, b.length - padLen));
}

function _decode(bytes) {
  if (bytes.length < 21) return null;
  const version = bytes[0];
  if (version !== 1 && version !== 2) return null;
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let o = 1;
  const type = bytes[o++];
  const ttl = bytes[o++];
  const ts = Number(dv.getBigUint64(o, false)); o += 8;
  const flags = bytes[o++];
  const len = dv.getUint16(o, false); o += 2;
  const sender = bytes.slice(o, o + 8); o += 8;
  let recipient = null;
  if (flags & FLAG_HAS_RECIPIENT) { recipient = bytes.slice(o, o + 8); o += 8; }
  if (o + len > bytes.length) return null;
  const payloadStart = o;
  let payload = bytes.slice(o, o + len); o += len;
  if (flags & FLAG_IS_COMPRESSED) {
    if (len < 2) return null;
    const origLen = dv.getUint16(payloadStart, false);
    // decompression is async; return the raw frame and let the caller decompress
    payload = { compressed: true, origLen, data: bytes.slice(payloadStart + 2, payloadStart + len) };
  }
  // signature is handled by decodePacket (it sits after the padded payload)
  return { version, type, ttl, ts, flags, sender, recipient, payload, sig: null, end: o };
}

export async function decompressPayload(pkt) {
  if (!(pkt.payload && pkt.payload.compressed)) return pkt;
  try {
    // copy: a sliced view over a padded frame can confuse Blob consumption
    const buf = await inflateRaw(new Uint8Array(pkt.payload.data));
    const raw = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
    if (raw.length !== pkt.payload.origLen) return null;
    pkt.payload = raw;
    return pkt;
  } catch { return null; }
}

// verify: iOS layout — signed region = full frame minus signature, with the
// TTL byte set to 0 (kept in place), the 0x02 flag cleared, then PKCS#7-padded
// to the next 256-byte block (same padding the signer used).
export async function verifyPacket(pkt, signPub) {
  if (!pkt.sig || !pkt._frame) return false;
  // signed region = the frame minus the signature
  const coreLen = pkt._frame.length - 64;
  const core = pkt._frame.slice(0, coreLen);
  const signed = core.slice();
  signed[2] = 0;                                 // ttl -> 0, byte kept
  signed[11] &= ~FLAG_HAS_SIGNATURE & 0xFF;      // signature flag cleared
  const padLen = 256 - (signed.length % 256);
  const padded = new Uint8Array(signed.length + padLen);
  padded.set(signed);
  padded.fill(padLen, signed.length);
  try { return await ed.verifyAsync(pkt.sig, padded, signPub); } catch { return false; }
}

export const bytes = { concat, utf8, deutf8, b64, unB64 };

