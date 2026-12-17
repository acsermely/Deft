// Official Noise XX test vectors (NoiseTestVectors.json from the bitchat repo,
// originally from the Noise framework's vector collection). Running them
// against our implementation byte-for-byte is the strongest proof that our
// handshake is interoperable with iOS/Android bitchat.
import { test, assert } from '/_barebone/v1/test.js';
import { HandshakeState } from './lib/noise.js';
import { x25519 } from './lib/crypto.js';

const hex = (h) => Uint8Array.from(h.match(/../g).map((x) => parseInt(x, 16)));
const dehex = (u) => [...u].map((b) => b.toString(16).padStart(2, '0')).join('');
const vectors = await (await fetch('/vectors.json')).json();

// iOS transport ciphertexts carry a 4-byte nonce prefix; these vectors were
// generated with plain Noise (no prefix), so we prepend nonce 0 when comparing.
function withNonce0(u) {
  const out = new Uint8Array(4 + u.length);
  out.set(new Uint8Array([0, 0, 0, 0]));
  out.set(u, 4);
  return out;
}

for (const v of vectors) {
  test(`official noise vector (${v.messages.length} messages)`, async () => {
    assert.equal(v.protocol_name, 'Noise_XX_25519_ChaChaPoly_SHA256');
    const init = new HandshakeState('initiator', hex(v.init_static), hex(v.init_prologue));
    const resp = new HandshakeState('responder', hex(v.resp_static), hex(v.resp_prologue));
    init._testEphemeral = hex(v.init_ephemeral);
    resp._testEphemeral = hex(v.resp_ephemeral);

    const payloads = v.messages.map((m) => hex(m.payload));
    const cts = v.messages.map((m) => hex(m.ciphertext));

    // -> e (+payload[0]); responder reads, replies <- e,ee,s,es (+payload[1]);
    // initiator reads, sends -> s,se (+payload[2]); responder reads.
    assert.equal(dehex(await init.writeMessage(payloads[0])), dehex(cts[0]), 'msg1');
    assert.equal(dehex(await resp.readMessage(cts[0])), dehex(payloads[0]), 'msg1 payload');
    assert.equal(dehex(await resp.writeMessage(payloads[1])), dehex(cts[1]), 'msg2');
    assert.equal(dehex(await init.readMessage(cts[1])), dehex(payloads[1]), 'msg2 payload');
    assert.equal(dehex(await init.writeMessage(payloads[2])), dehex(cts[2]), 'msg3');
    assert.equal(dehex(await resp.readMessage(cts[2])), dehex(payloads[2]), 'msg3 payload');
    // init_static/resp_static in these vectors are PRIVATE keys (cacophony/snow
    // format; iOS compares the learned key against bobKey.publicKey too).
    assert.equal(dehex(init.remoteStatic()), dehex(x25519.getPublicKey(hex(v.resp_static))), 'initiator learned responder static');
    assert.equal(dehex(resp.remoteStatic()), dehex(x25519.getPublicKey(hex(v.init_static))), 'responder learned initiator static');
    if (v.handshake_hash) {
      assert.equal(dehex(init.ss.getHandshakeHash()), v.handshake_hash, 'handshake hash');
      assert.equal(dehex(resp.ss.getHandshakeHash()), v.handshake_hash, 'handshake hash (resp)');
    }

    // transport messages (vector indices 3..end). The suites continue strict
    // alternation after the handshake, so msg4 is the responder's first send.
    // Vector bodies carry no nonce prefix; our transport ciphers add the
    // 4-byte BE counter, so compare the ciphertext after stripping it.
    const ti = await init.transportCiphers();
    const tr = await resp.transportCiphers();
    for (let i = 3; i < cts.length; i++) {
      const sender = (i - 3) % 2 === 0 ? tr : ti;
      const receiver = sender === ti ? tr : ti;
      const full = sender.send.encrypt(payloads[i]);
      assert.equal(dehex(full.slice(4)), dehex(cts[i]), `transport msg ${i}`);
      assert.equal(dehex(receiver.receive.decrypt(full)), dehex(payloads[i]), `transport decrypt ${i}`);
    }
  });
}
