// Noise XX handshake tests: initiator/responder agree on transport keys,
// handshake hash, and static keys are transmitted encrypted end to end.
import { test, assert } from '/_barebone/v1/test.js';
import { HandshakeState, SymmetricState, CipherState, initCrypto } from './lib/noise.js';
import { x25519 } from './lib/x25519.js';

const hex = b => [...b].map(x => x.toString(16).padStart(2, '0')).join('');

test('XX handshake completes and both sides derive the same keys', async () => {
  await initCrypto();
  const iPriv = x25519.randomPrivateKey();
  const rPriv = x25519.randomPrivateKey();
  const i = new HandshakeState('initiator', iPriv);
  const r = new HandshakeState('responder', rPriv);

  const m1 = await i.writeMessage();
  assert.equal(m1.length, 32 + 0); // -> e only, empty payload
  assert.equal((await r.readMessage(m1)).length, 0);

  const m2 = await r.writeMessage();
  assert.equal(m2.length, 32 + 48 + 16); // <- e, ee, s, es; empty payload still tagged
  assert.equal((await i.readMessage(m2)).length, 0);

  const m3 = await i.writeMessage();
  assert.equal(m3.length, 48 + 16); // -> s, se; empty payload tagged
  assert.equal((await r.readMessage(m3)).length, 0);

  assert(i.isComplete() && r.isComplete());

  // both learned the other's static public key
  assert.equal(hex(i.remoteStatic()), hex(x25519.getPublicKey(rPriv)));
  assert.equal(hex(r.remoteStatic()), hex(x25519.getPublicKey(iPriv)));

  const ci = await i.transportCiphers();
  const cr = await r.transportCiphers();
  assert.equal(hex(ci.send.key), hex(cr.receive.key));
  assert.equal(hex(ci.receive.key), hex(cr.send.key));
  assert.equal(hex(ci.handshakeHash), hex(cr.handshakeHash));

  // transport: initiator sends with c1, nonce ordering
  const pt = new TextEncoder().encode('hello mesh');
  const ct = ci.send.encrypt(pt);
  assert.equal(hex(cr.receive.decrypt(ct)), hex(pt));
  assert.throws(() => cr.receive.decrypt(ct)); // nonce replay rejected
});

test('prologue mismatch breaks decryption of message 2', async () => {
  await initCrypto();
  const enc = s => new TextEncoder().encode(s);
  const i = new HandshakeState('initiator', x25519.randomPrivateKey(), enc('a'));
  const r = new HandshakeState('responder', x25519.randomPrivateKey(), enc('b'));
  await r.readMessage(await i.writeMessage());
  await assert.rejects(i.readMessage(await r.writeMessage()));
});

test('corrupted handshake message fails to decrypt', async () => {
  await initCrypto();
  const i = new HandshakeState('initiator', x25519.randomPrivateKey());
  const r = new HandshakeState('responder', x25519.randomPrivateKey());
  const m1 = await i.writeMessage();
  await r.readMessage(m1);
  const m2 = await r.writeMessage();
  m2[40] ^= 0xff; // flip a bit inside the encrypted static
  await assert.rejects(i.readMessage(m2));
});

test('CipherState without a key passes plaintext through', () => {
  const cs = new CipherState();
  const pt = new Uint8Array([1, 2, 3]);
  assert.equal(hex(cs.encrypt(pt)), hex(pt));
});

test('CipherState nonce rollover throws', async () => {
  await initCrypto();
  const cs = new CipherState();
  cs.initializeKey(new Uint8Array(32));
  cs.nonce = 2 ** 32 - 1;
  assert.throws(() => cs.encrypt(new Uint8Array(4)));
});

test('SymmetricState sets up and produces a 32-byte hash', async () => {
  await initCrypto();
  const ss = new SymmetricState();
  await ss.mixKey(new Uint8Array(0));
  assert.equal(ss.hash.length, 32);
  assert(ss.hasKey());
});
