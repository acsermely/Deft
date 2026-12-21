// The files of an app's draft, read through the bridge. Kept between reads, because lint looks at every file after each
// write; a file is read again once it was written, and all of them when a new turn, Preview or check starts.
import { call } from '/_barebone/v1/bridge.js';

const cache = new Map();
const PARALLEL = 8;

export const forget = (slug, path) => { if (path) cache.get(slug)?.delete(path); else cache.delete(slug); };

/** [{ path, data: Uint8Array }] of every file in the draft. */
export async function readDraft(slug) {
  const { files } = await call('develop.files', { slug });
  const have = cache.get(slug) || new Map();
  cache.set(slug, have);
  for (const p of have.keys()) if (!files.some((f) => f.path === p)) have.delete(p);
  const todo = files.filter((f) => have.get(f.path)?.length !== f.size).map((f) => f.path);
  const next = async () => {
    for (let path = todo.shift(); path; path = todo.shift()) have.set(path, (await call('develop.read', { slug, path, bytes: true })).data);
  };
  await Promise.all(Array.from({ length: PARALLEL }, next));
  return files.map((f) => ({ path: f.path, data: have.get(f.path) }));
}
