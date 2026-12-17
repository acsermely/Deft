// bitchat packet codec tests: header layout, padding, compression flag, decode
// roundtrip, and rejection of truncated/corrupt frames.
import { test, assert } from '/_barebone/v1/test.js';
import { encodePacket, decodePacket, encodePacketAsync, decompressPayload, signPacket, verifyPacket, T, bytes, MAX_TTL } from './lib/packet.js';
import { HandshakeState, initCrypto } from './lib/noise.js';
import { x25519, ed } from './lib/crypto.js';

const sender = bytes.utf8('12345678'); // 8 bytes
const recip = bytes.utf8('abcdefgh');

test('header layout: fixed fields at known offsets', () => {
  const f = encodePacket(T.MESSAGE, 'hi', { senderId: sender, timestamp: 1234567890 });
  assert.equal(f[0], 1);            // version
  assert.equal(f[1], T.MESSAGE);    // type
  assert.equal(f[2], MAX_TTL);      // ttl
  const dv = new DataView(f.buffer);
  assert.equal(Number(dv.getBigUint64(3, false)), 1234567890);
  assert.equal(f[11], 0);           // flags: no recipient, not compressed
  // wire order: payloadLength (2 BE) at 12, then senderID at 14
  assert.equal(dv.getUint16(12, false), 2);
  assert.equal(bytes.deutf8(f.slice(14, 22)), '12345678');
  assert.equal(bytes.deutf8(f.slice(22, 24)), 'hi');
});

test('recipient flag set and parsed', () => {
  const f = encodePacket(T.MESSAGE, 'hi', { senderId: sender, recipientId: recip });
  assert.equal(f[11] & 0x01, 0x01);
  const p = decodePacket(f);
  assert.equal(bytes.deutf8(p.recipient), 'abcdefgh');
  // recipient follows the sender; payload comes last
  assert.equal(bytes.deutf8(p.payload), 'hi');
});

test('roundtrip with payloads near padding block sizes', () => {
  for (const size of [1, 99, 234, 235, 490, 1000]) {
    const payload = bytes.utf8('x'.repeat(size));
    const f = encodePacket(T.ANNOUNCE, payload, { senderId: sender });
    const p = decodePacket(f);
    assert.equal(p.type, T.ANNOUNCE);
    assert.equal(p.payload.length, size);
    assert.equal(bytes.deutf8(p.payload), 'x'.repeat(size));
  }
});

test('transport ciphertext carries a 4-byte nonce prefix (iOS useExtractedNonce)', () => {
  // build a full XX handshake in-process
  const mk = async (role) => {
    const priv = x25519.randomPrivateKey();
    return { priv, hs: new HandshakeState(role, priv) };
  };
  return (async () => {
    const A = await mk('initiator'); const B = await mk('responder');
    await B.hs.readMessage(await A.hs.writeMessage());
    await A.hs.readMessage(await B.hs.writeMessage());
    await B.hs.readMessage(await A.hs.writeMessage());
    const ca = await A.hs.transportCiphers();
    const cb = await B.hs.transportCiphers();
    const ct = ca.send.encrypt(new Uint8Array([1, 7]));
    assert.equal(ct.length, 4 + 2 + 16);
    const nonce = new DataView(ct.buffer).getUint32(0, false);
    assert.equal(nonce, 0);
    const pt = cb.receive.decrypt(ct);
    assert.equal(pt[1], 7);
    // replay is rejected
    assert.throws(() => cb.receive.decrypt(ct));
    // initiator sends with c1, responder with c2 — cross direction works
    const back = cb.send.encrypt(new Uint8Array([9]));
    assert.equal(ca.receive.decrypt(back)[0], 9);
  })();
});

test('padding: noise frames padded, broadcast types natural length (whitepaper §4.1)', () => {
  // MESSAGE goes out unpadded now — last byte is payload, not pad length.
  const f = encodePacket(T.MESSAGE, 'abc', { senderId: sender });
  assert.equal(bytes.deutf8(f.slice(-3)), 'abc');
  const p = decodePacket(f);
  assert.equal(bytes.deutf8(p.payload), 'abc');
  // NOISE_ENCRYPTED still padded; pad bytes all equal pad length.
  const n = encodePacket(T.NOISE_ENCRYPTED, new Uint8Array(30), { senderId: sender });
  const padLen = n[n.length - 1];
  assert(padLen >= 1 && padLen <= 255);
  for (let i = n.length - padLen; i < n.length; i++) assert.equal(n[i], padLen);
  assert.equal(decodePacket(n).payload.length, 30);
});

test('decode rejects truncated frame', () => {
  const f = encodePacket(T.MESSAGE, 'abc', { senderId: sender });
  assert.equal(decodePacket(f.slice(0, 10)), null);
});

test('decode rejects bad version', () => {
  const f = encodePacket(T.MESSAGE, 'abc', { senderId: sender });
  f[0] = 9;
  assert.equal(decodePacket(f), null);
});

test('payload length beyond frame is rejected', () => {
  const f = encodePacket(T.MESSAGE, 'abc', { senderId: sender });
  const dv = new DataView(f.buffer);
  const lenOff = f[11] & 0x01 ? 12 : 12; // payloadLength is always at offset 12
  dv.setUint16(lenOff, 0xffff, false);
  assert.equal(decodePacket(f), null);
});

test('async encode compresses large payloads and decompresses back', async () => {
  const text = bytes.utf8('bitchat '.repeat(80)); // 640 bytes, highly compressible
  const f = await encodePacketAsync(T.MESSAGE, text, { senderId: sender });
  const raw = decodePacket(f);
  assert(raw.payload.compressed, 'should be flagged compressed');
  const p = await decompressPayload(raw);
  assert(p, 'decompressPayload returned null');
  assert.equal(bytes.deutf8(p.payload), bytes.deutf8(text));
  assert.equal(bytes.deutf8(p.payload), bytes.deutf8(text));
});

test('async encode leaves small payloads uncompressed', async () => {
  const f = await encodePacketAsync(T.MESSAGE, 'hey', { senderId: sender });
  const p = decodePacket(f);
  assert(!(p.payload instanceof Object) || !p.payload.compressed);
  assert.equal(bytes.deutf8(p.payload), 'hey');
});

test('real iPhone announce: header order, TLVs, signature verifies', async () => {
  await initCrypto();
  const hex = (h) => Uint8Array.from(h.match(/../g).map((x) => parseInt(x, 16)));
  const dehex = (u) => [...u].map((b) => b.toString(16).padStart(2, '0')).join('');
  const frame = hex('010107000001a2291d500e020052f0a585fcb2a7bf120108616e6f6e3935303702206d61501eea0a38be58b0b010fc5f7a8281bf7f7026f9f26743d9c1f31a72d3680320fe2355746b839ac0a9122a5a9a9d11ba226c1f575f61a559b729bb0adc57531e050229036e891d172947768264ab858bf299e2519766295d229ab168dec0cad3eacc04d288ad0c69b5641269dbc25939edcfbfc86419816c297950f39519b4029c7ced06');
  assert.equal(frame.length, 168);
  const pkt = decodePacket(frame);
  assert(pkt, 'decodePacket returned null for the iPhone announce');
  assert.equal(pkt.type, 1, 'type');
  assert.equal(pkt.ttl, 7, 'ttl');
  assert.equal(dehex(pkt.sender), 'f0a585fcb2a7bf12', 'sender');
  // payload: raw TLV bytes between the sender and the 64-byte signature
  assert.equal(pkt.payload.length, 82, 'payload length');
  // TLVs: 0x01 nickname, 0x02 noiseKey (32), 0x03 signKey (32), 0x05 (2, unknown)
  const d = pkt.payload;
  const tlv = (i) => ({ t: d[i], len: d[i + 1], off: i + 2 });
  let o = 0; const found = [];
  while (o + 2 <= d.length) {
    const { t, len, off } = tlv(o);
    found.push({ t, len, val: d.slice(off, off + len) });
    o = off + len;
  }
  assert.equal(found.length, 4, 'TLV count');
  assert.equal(found[0].t, 0x01); assert.equal(dehex(found[0].val), dehex(bytes.utf8('anon9507')));
  assert.equal(found[1].t, 0x02); assert.equal(found[1].len, 32);
  assert.equal(found[2].t, 0x03); assert.equal(found[2].len, 32);
  assert.equal(found[3].t, 0x05); assert.equal(found[3].len, 2); // unknown, kept & ignored
  // signature verifies with the 0x03 signing key
  const ok = await verifyPacket(pkt, found[2].val);
  assert(ok, 'signature did not verify with the 0x03 key');
  // flipping one payload byte must fail verification
  const bad = frame.slice(); bad[24] ^= 0x01; // inside the nickname TLV
  const badPkt = decodePacket(bad);
  assert(badPkt, 'tampered frame no longer decodes');
  assert(!(await verifyPacket(badPkt, found[2].val)), 'tampered packet verified');
});

test('our signed announce round-trips through encode, decode and verify', async () => {
  await initCrypto();
  const priv = ed.utils.randomPrivateKey();
  const pub = await ed.getPublicKeyAsync(priv);
  const payload = bytes.concat(
    new Uint8Array([0x01, 8]), bytes.utf8('testnick'),
    new Uint8Array([0x02, 32]), crypto.getRandomValues(new Uint8Array(32)),
    new Uint8Array([0x03, 32]), crypto.getRandomValues(new Uint8Array(32)),
  );
  const frame = await encodePacketAsync(T.ANNOUNCE, payload, { senderId: sender });
  const signed = await signPacket(frame, priv);
  const pkt = decodePacket(signed);
  assert(pkt, 'round-trip decode failed');
  assert.equal(pkt.type, T.ANNOUNCE);
  assert.equal(bytes.deutf8(pkt.payload.slice(2, 10)), 'testnick');
  assert(await verifyPacket(pkt, pub), 'round-trip verify failed');
  // tampering with one payload byte breaks verification
  const bad = signed.slice(); bad[24] ^= 0x01;
  const badPkt = decodePacket(bad);
  assert(badPkt, 'tampered round-trip frame no longer decodes');
  assert(!(await verifyPacket(badPkt, pub)), 'tampered round-trip verified');
});

test('signPacket / verifyPacket roundtrip with a fresh ed25519 key', async () => {
  await initCrypto();
  const priv = ed.utils.randomPrivateKey();
  const pub = await ed.getPublicKeyAsync(priv);
  const f = encodePacket(T.MESSAGE, 'signed hello', { senderId: sender });
  const signed = await signPacket(f, priv);
  // flag set, 64-byte signature appended
  assert(signed[11] & 0x02, 'signature flag not set');
  assert.equal(signed.length, f.length + 64);
  const pkt = decodePacket(signed);
  assert(pkt.sig, 'signature missing after decode');
  assert(await verifyPacket(pkt, pub), 'verifyPacket rejected a valid packet');

  // flipped byte in the signed region must fail verification. Byte 0 is the
  // version byte and byte 12 is the payload length: flipping those makes
  // decodePacket reject (also a valid drop), so flip decodable bytes instead.
  {
    const bad0 = signed.slice(); bad0[0] ^= 0x01;
    assert.equal(decodePacket(bad0), null, 'bad version was decoded');
  }
  for (const idx of [1, 3, 14, 22, signed.length - 65]) {
    const bad = signed.slice();
    bad[idx] ^= 0x01;
    const bp = decodePacket(bad);
    assert(bp, `decodePacket failed at flipped byte ${idx}`);
    assert(!(await verifyPacket(bp, pub)), `verifyPacket accepted tampered byte ${idx}`);
  }

  // wrong key must fail too
  const other = ed.utils.randomPrivateKey();
  assert(!(await verifyPacket(pkt, await ed.getPublicKeyAsync(other))), 'verifyPacket accepted a foreign key');
});
