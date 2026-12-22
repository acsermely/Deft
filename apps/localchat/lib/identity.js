// Who a peer is. A peer ID is the first 8 bytes of SHA-256 of its Noise key, so an announce only counts when its
// sender ID matches the Noise key in it and it is signed with the signing key in it.
import { verifyPacket, bytes } from './packet.js';

const hex = (u) => [...u].map((x) => x.toString(16).padStart(2, '0')).join('');

/** The mesh peer ID (16 lowercase hex characters) of a Noise static public key. */
export async function peerIdOf(noisePub) {
  return hex(new Uint8Array(await crypto.subtle.digest('SHA-256', noisePub)).slice(0, 8));
}

/**
 * The { name, noisePub, signPub } of an announce, or null when it is not genuine. [pinned] is the signing key seen
 * first for this ID (base64): Noise keys are public, so without it anyone could announce someone else's Noise key with
 * a signing key of their own. A real peer never changes one key alone. The first announce heard for an ID is trusted.
 */
export async function readAnnounce(pkt, pinned) {
  const d = pkt.payload;
  let o = 0, name = null, noisePub = null, signPub = null;
  while (o + 2 <= d.length) {
    const t = d[o], len = d[o + 1], v = d.slice(o + 2, o + 2 + len);
    if (t === 0x01) name = bytes.deutf8(v);
    else if (t === 0x02) noisePub = v;
    else if (t === 0x03) signPub = v;
    o += 2 + len; // unknown TLVs (an iPhone's 0x05) are skipped
  }
  if (!name || noisePub?.length !== 32 || signPub?.length !== 32) return null;
  if (pinned && pinned !== bytes.b64(signPub)) return null;
  if ((await peerIdOf(noisePub)) !== hex(pkt.sender)) return null;
  if (!(await verifyPacket(pkt, signPub))) return null;
  return { name, noisePub, signPub };
}
