// The OpenRouter key at rest: encrypted with an AES key that lives in the phone's keystore (keystore.*). Only the
// ciphertext is kept in IndexedDB; the key text is held in memory while the page is open and is never logged.
import { call } from '/_barebone/v1/bridge.js';
import { getKv, setKv, delKv } from './db.js?v=23';

const ALIAS = 'agent-openrouter-key';
const enc = new TextEncoder();
const dec = new TextDecoder();
let cached = null;

async function ensureAlias() {
  const have = await call('keystore.list');
  if (!Array.isArray(have) || !have.includes(ALIAS)) await call('keystore.generate', { alias: ALIAS, alg: 'AES_256' });
}

export async function saveKey(key) {
  const clean = String(key).trim();
  await ensureAlias();
  const { iv, ciphertext } = await call('keystore.encrypt', { alias: ALIAS, data: enc.encode(clean) });
  await setKv('apiKey', { iv, ciphertext });
  cached = clean;
}

/** The stored key, or null when there is none or it cannot be decrypted (the user signs in again then). */
export async function loadKey() {
  if (cached) return cached;
  const rec = await getKv('apiKey');
  if (!rec) return null;
  try {
    const { data } = await call('keystore.decrypt', { alias: ALIAS, iv: rec.iv, ciphertext: rec.ciphertext });
    cached = dec.decode(data);
    return cached;
  } catch (e) {
    return null;
  }
}

export const hasStoredKey = async () => !!(await getKv('apiKey'));

export async function clearKey() {
  cached = null;
  await delKv('apiKey');
  try { await call('keystore.delete', { alias: ALIAS }); } catch (e) { /* the user may decline the confirm; the ciphertext is gone anyway */ }
}
