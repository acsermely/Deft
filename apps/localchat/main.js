// bitchat — mesh chat on the real bitchat wire protocol (BLE-only, no Nostr).
// lib/packet.js: binary codec + ed25519 signatures; lib/noise.js: Noise XX sessions.

import { call, on } from '/_barebone/v1/bridge.js';
import { back } from '/_barebone/v1/app.js';
import { store } from '/_barebone/v1/store.js';
import {
  encodePacket, encodePacketAsync, decodePacket, decompressPayload,
  signPacket, verifyPacket, T, PT, bytes, MAX_TTL,
} from './lib/packet.js';
import { peerIdOf, readAnnounce } from './lib/identity.js';
import { HandshakeState, initCrypto } from './lib/noise.js';
import { ed as _ed, x25519 } from './lib/crypto.js';
// Sign/verify need the async paths on the loaded ed25519 module; the
// synchronous ones require a manually injected sha512Sync which we never
// provide (lib/noise.js sets up the async sha512), so bind the async names
// directly to guard against a partially-populated module namespace.
const ed = {
  ..._ed,
  signAsync: (...a) => _ed.signAsync(...a),
  verifyAsync: (...a) => _ed.verifyAsync(...a),
  getPublicKeyAsync: (...a) => _ed.getPublicKeyAsync(...a),
};


const SERVICE_UUID = 'F47B5E2D-4A9E-4C5A-9B3F-8E1D2C3A4B5C';
const DEFAULT_MTU = 512; // iOS bleMaxMTU; a write/notification carries mtu-3 bytes
const CHAR_WRITE = 'A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D';
const CHAR_NOTIFY = 'A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D';
const DESC_UUID = '00002902-0000-1000-8000-00805f9b34fb';
const ADV_NAME = 'bitchat';

const { concat, utf8, deutf8, b64, unB64 } = bytes;

// ---- identity: Noise static (X25519) + signing (Ed25519) ----
const db = store('bc', { nick: '', noisePriv: null, signPriv: null, signPub: null, noisePub: null, peerId: null, fp: null, log: [], notifyMesh: false }, { version: 2 });
let me = { peerId: null, name: '', noisePriv: null, signPriv: null, signPub: null, fp: null };

async function initIdentity() {
  const v = db.value;
  me.name = v.nick;
  if (!v.noisePriv) {
    const np = x25519.randomPrivateKey();
    const sp = ed.utils.randomPrivateKey();
    // X25519 public key = DH(priv, base point u=9)
    const noisePub = x25519.getPublicKey(np);
    const signPub = await ed.getPublicKeyAsync(sp);
    const peerIdHex = await peerIdOf(noisePub);
    const fp = [...new Uint8Array(await crypto.subtle.digest('SHA-256', noisePub)).slice(0, 4)].map(x => x.toString(16).padStart(2, '0')).join('');
    me.peerIdHex = peerIdHex;
    me.peerId = Uint8Array.from(peerIdHex.match(/../g).map(h => parseInt(h, 16)));
    me.noisePub = noisePub;
    me.signPub = signPub;
    db.value = { ...v, noisePriv: b64(np), signPriv: b64(sp), noisePub: b64(noisePub), signPub: b64(signPub), peerId: peerIdHex, fp, nick: me.name || 'anon' + fp.slice(0, 4) };
  }
  const vv = db.value;
  me.noisePriv = unB64(vv.noisePriv);
  me.signPriv = unB64(vv.signPriv);
  me.signPub = unB64(vv.signPub);
  me.noisePub = unB64(vv.noisePub);
  me.peerIdHex = vv.peerId;
  me.peerId = Uint8Array.from(vv.peerId.match(/../g).map(h => parseInt(h, 16)));
  me.fp = vv.fp;
  if (!me.name) { me.name = vv.nick; }
}

// ---- state ----
let messages = db.value.log.filter(m => !(m.system && m.who === '· system')); // drop old protocol noise from the saved log
let peers = {};   // peerIdB64 -> {name, fp, signPubB64, noisePubB64, rssi, last}
let sessions = {}; // peerIdB64 -> {noise: HandshakeState-like, send, receive, role, established}
let currentRoom = '#mesh';
let pendingHandshakes = {}; // peerIdB64 -> HandshakeState (responder side)
let pendingInitiator = {}; // deviceId -> HandshakeState (initiator, awaiting msg2)
let subscribed = {}; // deviceId -> true (central subscribed to OUR characteristic)
let serverMtu = {}; // deviceId -> mtu reported by bleServerMtu
let inWrites = {}; // deviceId -> {parts: Map(offset->bytes), total} long-write assembly
let fragRx = {}; // fragKey(sender|id) -> {total, type, parts: Map(index->bytes), ts}
let peerDevice = {}; // peerIdHex -> deviceId of the link the peer was last seen on
let connectAttempt = {}; // deviceId -> ts of last outbound connect attempt

function saveLog() {
  let log = messages;
  if (log.length > 600) { log = log.slice(-400); messages = log; }
  db.value = { ...db.value, log };
}

function addLine(room, who, text, opts = {}) {
  messages.push({ room, who, text, ts: Date.now(), ...opts });
  saveLog();
  if (room === currentRoom) renderLog();
}

// Peer keys are the 16-char lowercase hex IDs the original uses on the wire.
const peerKey = arr => (arr instanceof Uint8Array
  ? [...arr].map(x => x.toString(16).padStart(2, '0')).join('')
  : String(arr));

// ---- dedup (LRU seen-set; iOS MessageDeduplicator dedups per MESSAGE, not
// per peer — key on everything that identifies one message) ----
const seen = new Map();
function seenCheck(frame) {
  // hash of the frame ignoring the TTL byte (relays mutate only byte 2)
  const k = b64(frame.slice(0, 2)) + ':' + b64(frame.slice(3));
  if (seen.has(k)) return false;
  seen.set(k, Date.now());
  if (seen.size > 1000) {
    const cut = Date.now() - 300000;
    for (const [key, t] of seen) if (t < cut) seen.delete(key);
  }
  return true;
}

// ---- BLE transport ----
const ble = { scanning: false, advertising: false, links: {}, mtu: {} };

async function bleStart() {
  const st = await call('ble.state');
  if (!st.enabled) { try { await call('android.ble.enable'); } catch { /* needs settings */ } }
  await call('ble.serverAddService', {
    service: SERVICE_UUID,
    // iOS exposes ONE characteristic with all four properties
    // (BLEService+LinkLayerPeripheralRole.swift):
    // .notify, .write, .writeWithoutResponse, .read — one pipe for
    // writes (in), notifications (out) and reads.
    characteristics: [
      {
        uuid: CHAR_WRITE,
        properties: ['read', 'write', 'writeWithoutResponse', 'notify'],
        permissions: ['read', 'write'],
      },
    ],
  });
  await call('ble.advertiseStart', {
    // iOS advertises ONLY the service UUID — no local name, for privacy.
    serviceUuids: [SERVICE_UUID],
  });
  ble.advertising = true;
  await call('ble.scanStart', { serviceUuids: [SERVICE_UUID] });
  ble.scanning = true;
  updateStatus();
}

// iOS advertises SERVICE UUID ONLY — no local name (maximum privacy,
// BLERadioController.advertisementData) and NO service data. The peer ID
// can NOT come from the advertisement; it is learned from the signed
// announce packet header senderID after we connect and the peer sends
// its announce. Mirrors BLEService+LinkLayerCentralRole didDiscover.
function onPeerFound(dev) {
  const key = dev.deviceId;
  const p = peers[key] || (peers[key] = {});
  p.rssi = dev.rssi;
  p.name = dev.name || p.name;
  updateStatus();
  if (!ble.links[key]) {
    if (connectAttempt[key] && Date.now() - connectAttempt[key] < 10000) return;
    connectAttempt[key] = Date.now();
    connectOut(key).catch(e => {
      delete ble.links[key];
      showStatus('connect to ' + key + ' failed: ' + e.message);
    });
  }
}

async function connectOut(deviceId) {
  ble.links[deviceId] = {};
  await call('ble.connect', { deviceId });
  await call('ble.discover', { deviceId });
  // bleNotifyStart resolves once the subscription is written to the peer
  // (docs): from here we are subscribed, like iOS after
  // didUpdateNotificationStateFor — announce + handshake go out now.
  await call('ble.notifyStart', { deviceId, service: SERVICE_UUID, characteristic: CHAR_NOTIFY });
  ble.mtu[deviceId] = DEFAULT_MTU;
  try {
    const r = await call('android.ble.requestMtu', { deviceId, mtu: DEFAULT_MTU });
    ble.mtu[deviceId] = r.mtu || DEFAULT_MTU;
  } catch { /* keep default */ }
  const ann = await encodePacketAsync(T.ANNOUNCE, encodeAnnounce(), { senderId: me.peerId });
  sendToDevice(deviceId, await signPacket(ann, me.signPriv));
  // No handshake here: the peer ID isn't known until its announce arrives, and
  // handshake packets must be addressed. sendPrivate starts one when needed.
}

// ---- BLE sends: size limits and bitchat fragment packets ----
// One send function per peer link (point 2). A device may sit on our central
// side (ble.links, we connected out) or on our server/peripheral side
// (subscribed, it connected to us and subscribed). Server links use
// serverMtu, central links use ble.mtu (DEFAULT_MTU when unknown).
function sendToDevice(deviceId, frame) {
  if (subscribed[deviceId]) {
    const limit = (serverMtu[deviceId] || DEFAULT_MTU) - 3;
    if (frame.length > limit) {
      fragmentSend(deviceId, frame);
      return;
    }
    call('ble.serverNotify', {
      deviceId, service: SERVICE_UUID, characteristic: CHAR_NOTIFY, data: frame,
    }).catch(e => showStatus('ble notify: ' + e.message));
    return;
  }
  if (ble.links[deviceId] !== undefined) {
    const limit = (ble.mtu[deviceId] || DEFAULT_MTU) - 3;
    if (frame.length > limit) {
      fragmentSend(deviceId, frame);
      return;
    }
    call('ble.write', {
      deviceId, service: SERVICE_UUID, characteristic: CHAR_WRITE,
      data: frame, writeType: 'noResponse',
    }).catch(e => showStatus('ble write: ' + e.message));
    return;
  }
  showStatus('no open link to ' + deviceId);
}

// Fragment packet (BLEOutboundFragmentPlanner.swift): type 0x20, payload =
// 8-byte fragment ID (BE) + index (2 BE) + total (2 BE) + original type (1) +
// data slice; inherits the original's sender/timestamp/ttl/recipient, unsigned.
function fragmentSend(deviceId, frame) {
  const limit = (subscribed[deviceId]
    ? (serverMtu[deviceId] || DEFAULT_MTU)
    : (ble.mtu[deviceId] || DEFAULT_MTU)) - 3;
  if (frame.length <= limit) return sendToDevice(deviceId, frame);
  const chunk = Math.max(64, limit - 42); // header 13 + sender 8 + recipient 8 + id/index/total/type 13
  const id = crypto.getRandomValues(new Uint8Array(8));
  const total = Math.ceil(frame.length / chunk);
  for (let i = 0, off = 0; i < total; i++, off += chunk) {
    const slice = frame.slice(off, Math.min(off + chunk, frame.length));
    const p = new Uint8Array(13 + slice.length);
    p.set(id, 0);
    const v = new DataView(p.buffer);
    v.setUint16(8, i, false);
    v.setUint16(10, total, false);
    p[12] = frame[1]; // original packet type
    p.set(slice, 13);
    // decode the original header fields we inherit (sender, recipient, ttl, ts)
    sendToDevice(deviceId, encodePacket(T.FRAGMENT, p, {
      senderId: frame.slice(14, 22),
      recipientId: (frame[11] & 1) ? frame.slice(22, 30) : null,
      ttl: frame[2],
      timestamp: Number(new DataView(frame.buffer, frame.byteOffset + 3).getBigUint64(0, false)),
    }));
  }
}
function broadcast(frame, exceptDeviceId) {
  // bleServerNotify without deviceId reaches every subscribed central and
  // returns {sent}; log failures instead of swallowing them.
  // Point 3: only use the no-target broadcast when the frame fits the
  // smallest serverMtu - 3 among subscribed devices; else fragment to each.
  let subs = Object.keys(subscribed);
  if (subs.length) {
    const minLimit = Math.min(...subs.map(d => (serverMtu[d] || DEFAULT_MTU) - 3));
    if (frame.length <= minLimit) {
      call('ble.serverNotify', { service: SERVICE_UUID, characteristic: CHAR_NOTIFY, data: frame })
        .then(r => { if (r && r.sent === 0) showStatus('no subscribed peers'); })
        .catch(e => showStatus('ble notify: ' + e.message));
    } else {
      for (const d of subs) fragmentSend(d, frame);
    }
  }
  for (const dev of Object.keys(ble.links)) {
    if (dev === exceptDeviceId) continue;
    sendToDevice(dev, frame);
  }
}

// ---- packet handling ----
// Anyone in range can send fragments: how much of them is held is limited.
const MAX_FRAGMENTS = 2048, MAX_ASSEMBLIES = 32;
function handleFrame(frame, fromDeviceId) {
  if (!seenCheck(frame)) return;
  const pkt = decodePacket(frame);
  if (!pkt) return;
  if (peerKey(pkt.sender) === peerKey(me.peerId)) return;

  // Fragment reassembly: payload = 8-byte fragment ID (BE) + index (2 BE)
  // + total (2 BE) + original type (1) + data (BLEFragmentAssemblyBuffer.swift).
  if (pkt.type === T.FRAGMENT) {
    const p = pkt.payload instanceof Uint8Array ? pkt.payload : null;
    if (!p || p.length < 13) return;
    const dv = new DataView(p.buffer, p.byteOffset);
    const total = dv.getUint16(10, false);
    const index = dv.getUint16(8, false);
    const ftype = p[12];
    if (!total || index >= total || total > MAX_FRAGMENTS) return;
    const key = peerKey(pkt.sender) + ':' + peerKey(p.slice(0, 8));
    if (!fragRx[key] && Object.keys(fragRx).length >= MAX_ASSEMBLIES) delete fragRx[Object.keys(fragRx)[0]]; // the oldest
    const st = fragRx[key] || (fragRx[key] = { total, type: ftype, parts: {}, ts: Date.now() });
    if (st.total !== total || st.type !== ftype) return;
    st.parts[index] = p.slice(13);
    if (Object.keys(st.parts).length < total) return;
    let full = new Uint8Array(0);
    for (let i = 0; i < total; i++) full = bytes.concat(full, st.parts[i]);
    delete fragRx[key];
    handleFrame(full, fromDeviceId); // seenCheck on the reassembled frame
    return;
  }
  for (const k of Object.keys(fragRx)) {
    if (Date.now() - fragRx[k].ts > 30000) delete fragRx[k];
  }

  const forOther = pkt.recipient && peerKey(pkt.recipient) !== peerKey(me.peerId);
  if (!forOther) switch (pkt.type) {
    case T.ANNOUNCE: handleAnnounce(pkt, fromDeviceId); break;
    case T.NOISE_HANDSHAKE: handleNoiseHandshake(pkt, fromDeviceId); break;
    case T.NOISE_ENCRYPTED: handleNoiseEncrypted(pkt, fromDeviceId); break;
    case T.MESSAGE: handlePlaintextMessage(pkt); break;
    // 0x21 (REQUEST_SYNC): the iPhone sends these with ttl 0; not supported yet.
    case T.REQUEST_SYNC: return;
  }

  // Packets addressed to us end here; only broadcasts and other peers' packets travel on.
  const forMe = pkt.recipient && peerKey(pkt.recipient) === peerKey(me.peerId);
  if (pkt.ttl > 1 && !forMe) {
    const fwd = frame.slice();
    fwd[2] = pkt.ttl - 1;
    broadcast(fwd, fromDeviceId);
  }
}

async function handleAnnounce(pkt, fromDeviceId) {
  try {
    const sid = peerKey(pkt.sender);
    const pin = () => peers[sid]?.signPubB64 || db.value.pins?.[sid];
    const a = await readAnnounce(pkt, pin());
    // the pin is read again: another announce for this ID may have been checked meanwhile
    if (!a || (pin() && pin() !== b64(a.signPub))) { showStatus('ignored an announce that is not genuine'); return; }
    peerDevice[sid] = fromDeviceId;
    const p = peers[sid] || (peers[sid] = {});
    // raw keys are read by the crypto paths (verifyPacket, Noise handshake,
    // peer list fingerprint); B64 copies are for display only.
    Object.assign(p, { name: a.name, noisePub: a.noisePub, noisePubB64: b64(a.noisePub), signPub: a.signPub, signPubB64: b64(a.signPub), last: Date.now() });
    if (!db.value.pins?.[sid]) {
      // kept across restarts, the newest 500
      db.value = { ...db.value, pins: Object.fromEntries([...Object.entries(db.value.pins || {}), [sid, p.signPubB64]].slice(-500)) };
    }
    // messages that arrived before this announce, queued in handlePlaintextMessage
    flushPendingQueue(sid);
    updateStatus();
    if (!$('#screen-list').hidden) renderPeers();
  } catch (e) { showStatus('announce failed: ' + e.message); }
}

// ---- Noise (private chats) ----
// The HandshakeState methods are async, so every step is awaited, and one
// peer's steps run in order (hsChain). XX msg1 is just the 32-byte ephemeral
// key: a resent msg1 always restarts the handshake as responder, so a retry
// from the iPhone is never mistaken for msg3. Every handshake packet carries
// our sender ID and the peer as recipient, like the iPhone's own (type 0x10,
// flag 0x01, unsigned).
const hsChain = {}; // sid -> promise of the last step
const pendingOut = {}; // sid -> texts waiting for a session
const hexToBytes = h => Uint8Array.from(h.match(/../g).map(x => parseInt(x, 16)));
function noisePacket(type, payload, sid) {
  return encodePacket(type, payload, { senderId: me.peerId, recipientId: hexToBytes(sid) });
}

function handleNoiseHandshake(pkt, fromDeviceId) {
  const sid = peerKey(pkt.sender);
  hsChain[sid] = (hsChain[sid] || Promise.resolve())
    .then(() => noiseStep(pkt.payload, sid, fromDeviceId))
    .catch(e => {
      delete pendingHandshakes[sid];
      showStatus('handshake failed: ' + e.message);
    });
}

async function noiseStep(msg, sid, fromDeviceId) {
  if (msg.length === 32) {
    // Anyone can send a msg1 with this ID, so the session and the link in use stay until the handshake is proven.
    const hs = new HandshakeState('responder', me.noisePriv);
    pendingHandshakes[sid] = hs;
    await hs.readMessage(msg);
    const msg2 = await hs.writeMessage();
    sendToDevice(fromDeviceId, noisePacket(T.NOISE_HANDSHAKE, msg2, sid));
    return;
  }
  const hs = pendingHandshakes[sid];
  if (!hs) throw new Error('no handshake in progress for a ' + msg.length + '-byte message');
  if (hs.role === 'initiator' && hs.pattern === 1) {
    await hs.readMessage(msg);
    const msg3 = await hs.writeMessage();
    sendToDevice(fromDeviceId, noisePacket(T.NOISE_HANDSHAKE, msg3, sid));
  } else if (hs.role === 'responder' && hs.pattern === 2) {
    await hs.readMessage(msg);
  } else {
    throw new Error('unexpected ' + msg.length + '-byte handshake message');
  }
  // The handshake proves which key the other side holds; the ID it claims must be that key's.
  if ((await peerIdOf(hs.remoteStatic())) !== sid) throw new Error('the key does not belong to ' + (peers[sid]?.name || 'this peer'));
  const { send, receive } = await hs.transportCiphers();
  peerDevice[sid] = fromDeviceId;
  sessions[sid] = { send, receive, established: true, remoteStatic: hs.remoteStatic() };
  delete pendingHandshakes[sid];
  showStatus('secure session with ' + (peers[sid]?.name || 'peer') + ' established');
  const waiting = pendingOut[sid] || [];
  delete pendingOut[sid];
  for (const text of waiting) sendPrivate(sid, text);
}

async function startHandshake(sid) {
  if (pendingHandshakes[sid]) return;
  const dev = peerDevice[sid];
  if (!dev) throw new Error('no link to ' + (peers[sid]?.name || sid));
  const hs = new HandshakeState('initiator', me.noisePriv);
  pendingHandshakes[sid] = hs;
  const msg1 = await hs.writeMessage();
  sendToDevice(dev, noisePacket(T.NOISE_HANDSHAKE, msg1, sid));
}

function handleNoiseEncrypted(pkt, fromDeviceId) {
  const sid = peerKey(pkt.sender);
  peerDevice[sid] ||= fromDeviceId; // to answer on; an established link moves only with a message that decrypts
  const s = sessions[sid];
  if (!s || !s.established) { rehandshake(sid, 'no secure session'); return; }
  try {
    const pt = s.receive.decrypt(pkt.payload);
    peerDevice[sid] = fromDeviceId;
    handlePrivatePayload(pt, sid);
  } catch (e) { rehandshake(sid, 'could not decrypt (' + e.message + ')'); }
}

// The peer still uses a session we no longer have (localchat reloaded, or keys
// went out of step). Start a new handshake: the iPhone resets its session when
// a msg1 arrives and resends the messages we never acknowledged. At most once
// every 10 s per peer.
const rehandshakeAt = {};
function rehandshake(sid, why) {
  if (pendingHandshakes[sid] || Date.now() - (rehandshakeAt[sid] || 0) < 10000) return;
  rehandshakeAt[sid] = Date.now();
  delete sessions[sid];
  showStatus(why + ' with ' + (peers[sid]?.name || 'peer') + ', starting a new one');
  startHandshake(sid).catch(e => showStatus('handshake failed: ' + e.message));
}

const seenDM = new Set();
function sendDelivered(sid, id) {
  const s = sessions[sid];
  if (!s || !peerDevice[sid]) return;
  const payload = bytes.concat(new Uint8Array([PT.DELIVERED]), bytes.utf8(id));
  sendToDevice(peerDevice[sid], noisePacket(T.NOISE_ENCRYPTED, s.send.encrypt(payload), sid));
}

function handlePrivatePayload(pt, sid) {
  // NoisePayload per the original: [type_byte][data] — one byte, no version prefix.
  if (!pt.length) return;
  const sub = pt[0];
  const rest = pt.slice(1);
  if (sub === PT.PRIVATE_MESSAGE) {
    // PrivateMessagePacket TLV: 0x00 messageID, 0x01 content
    try {
      let o = 0, content = null, id = null;
      while (o + 2 <= rest.length) {
        const t = rest[o], len = rest[o + 1], v = rest.slice(o + 2, o + 2 + len);
        if (t === 0x00) id = deutf8(v);
        if (t === 0x01) content = deutf8(v);
        o += 2 + len;
      }
      if (content == null) return;
      // The iPhone resends a private message until it gets a delivery ack:
      // ack every copy, show each message ID once.
      if (id) sendDelivered(sid, id);
      if (id && seenDM.has(id)) return;
      if (id) seenDM.add(id);
      const p = peers[sid] || {};
      addLine('@' + (p.name || 'peer'), p.name || 'peer', content, { dm: true });
      maybeNotify(p.name || 'peer', content);
    } catch { /* bad payload */ }
  } else if (sub === PT.DELIVERED) {
    showStatus('message delivered');
  }
}

// per-sender queue for messages that arrive before the sender's announce
// (public messages are signed with the key that the announce carries).
const pendingQueue = {}; // sidHex -> [{pkt, ts}]
const QUEUE_MAX = 20, QUEUE_TTL = 60000;

function queuePending(sid, pkt) {
  const q = pendingQueue[sid] || (pendingQueue[sid] = []);
  const now = Date.now();
  while (q.length && now - q[0].ts > QUEUE_TTL) q.shift();
  q.push({ pkt, ts: now });
  while (q.length > QUEUE_MAX) q.shift();
}

async function flushPendingQueue(sid) {
  const q = pendingQueue[sid];
  if (!q || !q.length) return;
  delete pendingQueue[sid];
  const p = peers[sid];
  const signPub = p && p.signPub;
  if (!signPub) return;
  for (const { pkt } of q) {
    const ok = await verifyPacket(pkt, signPub);
    if (!ok) { showStatus('dropped unsigned/invalid message'); continue; }
    addLine('#mesh', (p && p.name) || 'peer', deutf8(pkt.payload));
    maybeNotify((p && p.name) || 'peer', deutf8(pkt.payload), { mesh: true });
  }
}

function handlePlaintextMessage(pkt) {
  // iOS BLEPublicMessageHandler: payload is RAW UTF-8. Drop unsigned
  // packets and self-echoes, reject broadcasts older than 6 h.
  if (!pkt.sig) return;
  if (pkt.ttl !== 0 && peerKey(pkt.sender) === peerKey(me.peerId)) return;
  const sid = peerKey(pkt.sender);
  const p = peers[sid];
  const signPub = p && p.signPub;
  if (!signPub) {
    // no key yet: the announce may not have arrived. Queue, don't drop.
    queuePending(sid, pkt);
    return;
  }
  verifyPacket(pkt, signPub).then(ok => {
    if (!ok) { showStatus('dropped unsigned/invalid message'); return; }
    const content = deutf8(pkt.payload);
    addLine('#mesh', (p && p.name) || 'peer', content);
    maybeNotify((p && p.name) || 'peer', content, { mesh: true });
  });
}

// ---- announce: TLV payload per the original clients ----
// TLV types: 0x01 nickname, 0x02 noisePublicKey, 0x03 signingPublicKey.
// Announces are ed25519-signed (signature excludes the TTL byte).
function tlv(type, value) {
  return bytes.concat(new Uint8Array([type, value.length]), value);
}
const tlvWire = tlv; // 1-byte-length TLV used in DM payloads and announces
function encodeAnnounce() {
  return bytes.concat(
    tlv(0x01, bytes.utf8(me.name || 'anon')),
    tlv(0x02, me.noisePub),
    tlv(0x03, me.signPub),
  );
}
async function announce() {
  const frame = await encodePacketAsync(T.ANNOUNCE, encodeAnnounce(), { senderId: me.peerId });
  broadcast(await signPacket(frame, me.signPriv));
}

async function sendPublic(text) {
  addLine('#mesh', me.name || 'anon', text, { mine: true });
  // iOS BLEPublicMessageHandler: the MESSAGE payload is RAW UTF-8 text —
  // no TLV, no nickname. Identity = packet header senderID; nickname comes
  // from the sender's signed announce; the packet MUST be signed or the
  // message is dropped ("missing/invalid signature").
  const frame = encodePacket(T.MESSAGE, utf8(text), { senderId: me.peerId || new Uint8Array(8) });
  broadcast(await signPacket(frame, me.signPriv));
}

async function sendPrivate(sidHex, text) {
  const s = sessions[sidHex];
  if (!s || !s.established) {
    (pendingOut[sidHex] = pendingOut[sidHex] || []).push(text);
    showStatus('starting a secure session; the message goes out when it is ready');
    startHandshake(sidHex).catch(e => showStatus('handshake failed: ' + e.message));
    return;
  }
  const payload = bytes.concat(
    new Uint8Array([PT.PRIVATE_MESSAGE]),
    tlvWire(0x00, bytes.utf8(crypto.randomUUID().toUpperCase())), // 0x00 messageID
    tlvWire(0x01, bytes.utf8(text)),  // 0x01 content
  );
  const ct = s.send.encrypt(payload);
  const pkt = noisePacket(T.NOISE_ENCRYPTED, ct, sidHex);
  if (peerDevice[sidHex]) {
    sendToDevice(peerDevice[sidHex], pkt);
  } else {
    showStatus('no link to ' + sidHex + ', message not sent');
  }
  const p = peers[sidHex] || {};
  addLine('@' + (p.name || 'peer'), me.name, text, { mine: true });
}

// ---- foreground service ----
let fgsRunning = false;
async function startService() {
  try {
    await call('foreground.start', { type: 'connectedDevice', title: 'localchat mesh running', text: Object.keys(peers).length + ' peer(s) in range' });
    fgsRunning = true;
  } catch (e) { showStatus('service: ' + e.message); }
  updateSettings();
}

function maybeNotify(who, text, opts = {}) {
  if (opts.mesh && !db.value.notifyMesh) return; // mesh broadcasts notify only if toggled on
  call('notifications.post', { title: 'localchat · ' + who, body: text.slice(0, 80) }).catch(() => {});
}

// ---- UI ----
const $ = s => document.querySelector(s);

function show(name) {
  $('#screen-list').hidden = name !== 'list';
  $('#screen-chat').hidden = name !== 'chat';
  $('#screen-settings').hidden = name !== 'settings';
}

function updateStatus() {
  const n = Object.keys(peers).length;
  const parts = [ble.scanning && 'scanning', ble.advertising && 'advertising'].filter(Boolean).join(' + ');
  $('#mesh-status').textContent = n + ' peer' + (n === 1 ? '' : 's') + ' · ' + (parts || 'idle') + (fgsRunning ? ' · service on' : '');
}

function renderPeers() {
  const el = $('#peer-list');
  const mk = (title, sub, go) => {
    const b = document.createElement('button');
    b.className = 'bb-cell';
    const body = document.createElement('span');
    body.className = 'bb-cell-body';
    const t = document.createElement('span');
    t.className = 'bb-body bb-cell-title';
    t.textContent = title;
    const s = document.createElement('span');
    s.className = 'bb-footnote bb-cell-sub';
    s.textContent = sub;
    body.append(t, s);
    b.append(body, document.createElement('bb-icon'));
    b.addEventListener('click', go);
    el.appendChild(b);
  };
  el.replaceChildren();
  mk('#mesh', 'public channel · ' + messages.filter(m => m.room === '#mesh').length + ' messages', () => openRoom('#mesh'));
  for (const room of new Set(messages.filter(m => m.dm).map(m => m.room))) {
    mk(room.slice(1), 'direct message', () => openRoom(room));
  }
  for (const [sid, p] of Object.entries(peers)) {
    if (p.name && p.name !== me.name) {
      const enc = sessions[sid]?.established ? 'secure session' : 'no session yet';
      mk('+ ' + p.name, (p.rssi | 0) + ' dBm · ' + enc, () => openRoom('@' + p.name, sid));
    }
  }
  if (!el.children.length) {
    const d = document.createElement('p');
    d.className = 'bb-footnote';
    d.textContent = 'No peers yet. Keep localchat open on two phones in the same room.';
    el.appendChild(d);
  }
}

function renderLog() {
  const el = $('#chat-log');
  const frag = document.createDocumentFragment();
  for (const m of messages.filter(m => m.room === currentRoom)) {
    const div = document.createElement('div');
    div.className = 'chat-line' + (m.dm ? ' dm' : '') + (m.system ? ' system' : '');
    const w = document.createElement('span'); w.className = 'when'; w.textContent = new Date(m.ts).toTimeString().slice(0, 5);
    const who = document.createElement('span'); who.className = 'who';
    who.textContent = (m.room === '#mesh' ? '<' : '*') + m.who + (m.room === '#mesh' ? '>' : ':');
    const tx = document.createElement('span'); tx.className = 'text'; tx.textContent = m.text;
    div.append(w, who, tx);
    frag.appendChild(div);
  }
  el.replaceChildren(frag);
  el.scrollTop = el.scrollHeight;
}

// The keyboard makes the log shorter: a chat that shows its newest message keeps it in view.
{
  const log = $('#chat-log');
  let atEnd = true;
  log.addEventListener('scroll', () => { atEnd = log.scrollHeight - log.scrollTop - log.clientHeight < 48; }, { passive: true });
  new ResizeObserver(() => { if (atEnd) log.scrollTop = log.scrollHeight; }).observe(log);
}

function openRoom(room, sidB64) {
  currentRoom = room;
  currentDM = sidB64 || null;
  $('#chat-title').textContent = room;
  $('#chat-sub').textContent = room === '#mesh' ? 'public channel' : 'end-to-end encrypted';
  renderLog();
  show('chat');
}
let currentDM = null;

function showSystem(text) {
  addLine(currentRoom, '· system', text, { system: true });
}

// Transport/protocol events: shown as a transient status line, never logged.
let statusTimer = null;
function showStatus(text) {
  const el = $('#chat-status');
  el.textContent = text;
  el.hidden = false;
  clearTimeout(statusTimer);
  statusTimer = setTimeout(() => { el.hidden = true; }, 6000);
}

function updateSettings() {
  $('#nick-input').value = me.name;
  $('#fingerprint-out').textContent = db.value.fp || '—';
  $('#mesh-detail').textContent = Object.keys(peers).length + ' peers seen · service ' + (fgsRunning ? 'running' : 'off');
  $('#btn-service').textContent = fgsRunning ? 'Mesh service running' : 'Start mesh service';
  const on = !!db.value.notifyMesh;
  $('#btn-mesh-notify').textContent = on ? 'On' : 'Off';
  $('#btn-mesh-notify').setAttribute('aria-pressed', String(on));
}

// ---- commands ----
function handleCommand(input) {
  const [cmd, ...rest] = input.trim().split(/\s+/);
  const arg = rest.join(' ');
  switch (cmd) {
    case '/nick':
      if (!arg) { showSystem('usage: /nick <name>'); return; }
      me.name = arg.slice(0, 20);
      db.value = { ...db.value, nick: me.name };
      announce(); showSystem('you are now known as ' + me.name); updateSettings();
      return;
    case '/slap': {
      const line = me.name + ' slaps ' + (arg || 'them') + ' around a bit with a large trout';
      addLine('#mesh', '· action', line, { system: true });
      sendPublic('/me ' + line);
      return;
    }
    case '/help':
      showSystem('/nick <name> · /slap <who> · /help (DMs: open a peer)');
      return;
    default:
      showSystem('unknown command — /help');
  }
}

// ---- bridge events ----
// bleScanResult events can carry an error (no deviceId): show the code once
// and drop them, they are not connectable peers.
const scanErrorsShown = new Set();
on('ble.scanResult', ev => {
  if (ev.error) {
    if (!scanErrorsShown.has(ev.error.code || ev.error)) {
      scanErrorsShown.add(ev.error.code || ev.error);
      showStatus('ble scan: ' + (ev.error.code || ev.error));
    }
    return;
  }
  onPeerFound(ev);
});
on('ble.connection', ev => {
  if (!ev.connected) {
    delete ble.links[ev.deviceId];
    delete ble.mtu[ev.deviceId];
    delete pendingInitiator[ev.deviceId];
    const sid = Object.keys(peerDevice).find(k => peerDevice[k] === ev.deviceId);
    if (sid) delete peerDevice[sid];
    updateStatus();
  }
});
on('ble.mtu', ev => { if (ev.mtu) ble.mtu[ev.deviceId] = ev.mtu; });
on('ble.serverConnection', ev => {
  updateStatus();
  if (!ev.connected) {
    delete subscribed[ev.deviceId];
    delete serverMtu[ev.deviceId];
    delete inWrites[ev.deviceId];
    const sid = Object.keys(peerDevice).find(k => peerDevice[k] === ev.deviceId);
    if (sid) delete peerDevice[sid];
  }
});
// didSubscribeTo moment: announce so the central learns who we are.
on('ble.serverSubscription', ev => {
  if (ev.subscribed) {
    subscribed[ev.deviceId] = true;
    announce();
  } else {
    delete subscribed[ev.deviceId];
  }
});
on('ble.serverMtu', ev => {
  if (ev.mtu) serverMtu[ev.deviceId] = ev.mtu;
});
// Long writes: prepared parts carry an offset; act only on execute.
on('ble.serverWriteRequest', ev => {
  if (ev.prepared) {
    const st = inWrites[ev.deviceId] || (inWrites[ev.deviceId] = { parts: {} });
    st.parts[ev.offset || 0] = ev.data || new Uint8Array(0);
    if (ev.responseNeeded) call('ble.serverRespond', { requestId: ev.requestId, status: 0 }).catch(e => showStatus('ble respond: ' + e.message));
    return;
  }
  const frame = ev.data || new Uint8Array(0);
  if (frame.length) handleFrame(frame, ev.deviceId);
  if (ev.responseNeeded) call('ble.serverRespond', { requestId: ev.requestId, status: 0 }).catch(e => showStatus('ble respond: ' + e.message));
});
on('ble.serverExecuteWrite', ev => {
  const st = inWrites[ev.deviceId];
  if (!st) return;
  delete inWrites[ev.deviceId];
  if (!ev.execute) return; // client aborted the long write
  const offsets = Object.keys(st.parts).map(Number).sort((a, b) => a - b);
  let full = new Uint8Array(0);
  for (const o of offsets) {
    if (o !== full.length) return; // gap — drop
    full = bytes.concat(full, st.parts[o]);
  }
  if (full.length) handleFrame(full, ev.deviceId);
});
on('ble.characteristic', ev => {
  // Android reports UUIDs in lowercase; ours are uppercase constants.
  if (String(ev.characteristic).toLowerCase() !== CHAR_NOTIFY.toLowerCase() || !ev.data) return;
  const frame = ev.data;
  if (frame.length) handleFrame(frame, ev.deviceId);
});
// ---- wiring ----
$('#composer').addEventListener('submit', ev => {
  ev.preventDefault();
  const input = $('#chat-input');
  const text = input.value.trim();
  if (!text) return;
  input.value = '';
  if (text.startsWith('/')) { handleCommand(text); return; }
  if (currentRoom === '#mesh') sendPublic(text);
  else {
    // A DM room reopened from the saved log has no peer ID yet: find it by name.
    const sid = currentDM || Object.keys(peers).find(k => '@' + peers[k].name === currentRoom);
    if (sid) sendPrivate(sid, text);
    else showSystem('that peer is not in range yet');
  }
});

$('#btn-back').addEventListener('click', () => { show('list'); renderPeers(); });
// Android system back: mirror the in-app back buttons. Return false to let the
// system back leave the app when the list is already showing.
back(() => {
  if (!$('#screen-chat').hidden || !$('#screen-settings').hidden) {
    show('list'); renderPeers(); updateStatus();
    return true; // consumed: went back one screen
  }
  return false; // on the list: let the system back close the app
});
$('#btn-settings').addEventListener('click', () => { updateSettings(); show('settings'); });
$('#btn-settings-back').addEventListener('click', () => { show('list'); renderPeers(); });
$('#btn-service').addEventListener('click', startService);
$('#btn-mesh-notify').addEventListener('click', () => {
  db.value = { ...db.value, notifyMesh: !db.value.notifyMesh };
  updateSettings();
});

$('#nick-input').addEventListener('change', ev => {
  me.name = ev.target.value.trim().slice(0, 20) || me.name;
  db.value = { ...db.value, nick: me.name };
  announce();
});

$('#btn-wipe').addEventListener('click', () => $('#wipe-sheet').showModal());
$('#wipe-sheet').addEventListener('close', ev => {
  if (ev.target.returnValue !== 'wipe') return;
  messages.length = 0; // nothing may log the old log back before the reload
  db.value = { nick: '', noisePriv: null, signPriv: null, signPub: null, noisePub: null, peerId: null, fp: null, log: [] };
  // store.js persists on a 250 ms debounce: reloading now would cancel the write
  setTimeout(() => location.reload(), 500);
});

setInterval(() => { if (ble.scanning) announce(); }, 15000);

// boot
(async () => {
  await initCrypto();
  await initIdentity();
  renderPeers();
  renderLog();
  updateStatus();
  show('list');
  try { await bleStart(); } catch (e) { showSystem('bluetooth: ' + e.message); }
  await startService();
})();
