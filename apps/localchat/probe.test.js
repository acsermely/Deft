import { test, assert } from '/_barebone/v1/test.js';
import { encodePacketAsync, decodePacket, T, bytes } from './lib/packet.js';

test('same bytes, different wrapper', async () => {
  const text = bytes.utf8('bitchat '.repeat(80));
  const f = await encodePacketAsync(T.MESSAGE, text, { senderId: bytes.utf8('12345678') });
  const raw = decodePacket(f);
  const d = raw.payload.data;
  // same arrayBuffer + offsets, plain inflate call (not via decompressPayload)
  const out = await new Response(new Blob([new Uint8Array(d.buffer, d.byteOffset, d.length)]).stream().pipeThrough(new DecompressionStream('deflate'))).arrayBuffer();
  assert.equal(out.byteLength, 640, 'plain view inflate ' + out.byteLength);
});
