// Only genuine announces count: the sender ID, the Noise key, the signing key and the signature belong together.
import { test, assert } from '/_barebone/v1/test.js';
import { encodePacketAsync, decodePacket, signPacket, T, bytes } from './lib/packet.js';
import { peerIdOf, readAnnounce } from './lib/identity.js';
import { initCrypto } from './lib/noise.js';
import { ed } from './lib/crypto.js';

const unhex = (h) => Uint8Array.from(h.match(/../g).map((x) => parseInt(x, 16)));
const tlv = (t, v) => bytes.concat(new Uint8Array([t, v.length]), v);
const random = () => crypto.getRandomValues(new Uint8Array(32));

async function announce({ noise, signPriv, claim, id }) {
  const signPub = claim || await ed.getPublicKeyAsync(signPriv);
  const payload = bytes.concat(tlv(1, bytes.utf8('ana')), tlv(2, noise), tlv(3, signPub));
  const frame = await encodePacketAsync(T.ANNOUNCE, payload, { senderId: unhex(id || await peerIdOf(noise)) });
  return { pkt: decodePacket(await signPacket(frame, signPriv)), signPub };
}

test('a genuine announce is read, also with its own key pinned', async () => {
  await initCrypto();
  const { pkt, signPub } = await announce({ noise: random(), signPriv: ed.utils.randomPrivateKey() });
  assert.equal((await readAnnounce(pkt))?.name, 'ana');
  assert.equal((await readAnnounce(pkt, bytes.b64(signPub)))?.name, 'ana');
});

test('a real iPhone announce is read', async () => {
  await initCrypto();
  const pkt = decodePacket(unhex('010107000001a2291d500e020052f0a585fcb2a7bf120108616e6f6e3935303702206d61501eea0a38be58b0b010fc5f7a8281bf7f7026f9f26743d9c1f31a72d3680320fe2355746b839ac0a9122a5a9a9d11ba226c1f575f61a559b729bb0adc57531e050229036e891d172947768264ab858bf299e2519766295d229ab168dec0cad3eacc04d288ad0c69b5641269dbc25939edcfbfc86419816c297950f39519b4029c7ced06'));
  assert.equal((await readAnnounce(pkt))?.name, 'anon9507');
});

test('impostors are refused', async () => {
  await initCrypto();
  const noise = random(), mine = ed.utils.randomPrivateKey(), theirs = ed.utils.randomPrivateKey();
  const { signPub } = await announce({ noise, signPriv: theirs });
  const swapped = await announce({ noise, signPriv: mine });
  assert.equal(await readAnnounce(swapped.pkt, bytes.b64(signPub)), null, 'their Noise key with another signing key');
  const stolenId = await announce({ noise: random(), signPriv: mine, id: await peerIdOf(noise) });
  assert.equal(await readAnnounce(stolenId.pkt), null, 'their ID with another Noise key');
  const wrongSignature = await announce({ noise, signPriv: mine, claim: signPub });
  assert.equal(await readAnnounce(wrongSignature.pkt), null, 'signed with a key it does not name');
  const { pkt } = await announce({ noise, signPriv: theirs });
  pkt.sig = null;
  assert.equal(await readAnnounce(pkt), null, 'unsigned');
});
