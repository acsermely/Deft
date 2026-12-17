// RFC 7748 test vectors + basic invariants for the vendored x25519.
import { test, assert } from '/_barebone/v1/test.js';
import { x25519 } from './lib/x25519.js';

const H = s => Uint8Array.from(s.match(/.{1,2}/g), h => parseInt(h, 16));
const hex = b => [...b].map(x => x.toString(16).padStart(2, '0')).join('');

test('RFC 7748 vector: Diffie-Hellman', () => {
  const a = H('77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a');
  const aPub = x25519.getPublicKey(a);
  assert.equal(hex(aPub), '8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a');

  const b = H('5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb');
  const bPub = x25519.getPublicKey(b);
  assert.equal(hex(bPub), 'de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f');

  const k1 = x25519.getSharedSecret(a, bPub);
  const k2 = x25519.getSharedSecret(b, aPub);
  assert.equal(hex(k1), '4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742');
  assert.equal(hex(k2), hex(k1));
});

test('public key is deterministic', () => {
  const priv = new Uint8Array(32).fill(7);
  assert.equal(hex(x25519.getPublicKey(priv)), hex(x25519.getPublicKey(priv)));
});

test('shared secret agrees for random keypairs', () => {
  const a = x25519.randomPrivateKey(), b = x25519.randomPrivateKey();
  assert.equal(
    hex(x25519.getSharedSecret(a, x25519.getPublicKey(b))),
    hex(x25519.getSharedSecret(b, x25519.getPublicKey(a))),
  );
});

test('rejects low-order result', () => {
  // all-zero public key yields zero shared secret -> must throw
  assert.throws(() => x25519.getSharedSecret(x25519.randomPrivateKey(), new Uint8Array(32)));
});
