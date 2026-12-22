import { test, assert } from '/_barebone/v1/test.js';
import { begin, undo, canUndo, useStore } from './file-undo.js';

const kept = new Map();
useStore({ getKv: async (k) => kept.get(k), setKv: async (k, v) => { kept.set(k, structuredClone(v)); }, delKv: async (k) => { kept.delete(k); } });

const enc = (s) => new TextEncoder().encode(s);
const dec = (b) => new TextDecoder().decode(b);

/** Files in memory behind the bridge's file methods: path -> text, folders implied or in `dirs`. */
function disk(files, dirs = new Set()) {
  const isDir = (p) => dirs.has(p) || Object.keys(files).some((f) => f.startsWith(`${p}/`));
  const all = (p) => Object.keys(files).filter((f) => f === p || f.startsWith(`${p}/`));
  const run = {
    'files.stat': ({ path }) => ({ exists: path in files || isDir(path), isDir: isDir(path), size: (files[path] || '').length }),
    'files.read': ({ path }) => { if (!(path in files)) throw new Error('not a file'); return { data: enc(files[path]) }; },
    'files.listDir': ({ path }) => [...new Set(all(path).map((f) => f.slice(path.length + 1).split('/')[0]))].map((n) => ({ path: `${path}/${n}`, isDir: isDir(`${path}/${n}`), size: (files[`${path}/${n}`] || '').length })),
    'files.write': ({ path, data }) => { files[path] = dec(data); },
    'files.mkdir': ({ path }) => { dirs.add(path); },
    'files.delete': ({ path }) => { for (const f of all(path)) delete files[f]; dirs.delete(path); },
    'files.move': ({ from, to }) => { for (const f of all(from)) { files[to + f.slice(from.length)] = files[f]; delete files[f]; } },
  };
  return async (method, args) => run[method](args);
}

async function change(turn, name, args, work) {
  const step = await turn.before(name, args);
  work();
  await step.done();
}

test('a turn of edits, a new file, a move and a deleted folder goes back in one undo', async () => {
  const files = { 'a.txt': 'one', 'd/x.txt': 'x', 'd/s/y.txt': 'y' };
  const was = { ...files };
  const call = disk(files);
  const turn = begin(call);
  await change(turn, 'write', { path: 'a.txt' }, () => { files['a.txt'] = 'two'; });
  await change(turn, 'edit', { path: 'a.txt' }, () => { files['a.txt'] = 'three'; });
  await change(turn, 'write', { path: 'new.txt' }, () => { files['new.txt'] = 'n'; });
  await change(turn, 'rename', { path: 'a.txt', name: 'b.txt' }, () => { files['b.txt'] = files['a.txt']; delete files['a.txt']; });
  await change(turn, 'delete', { path: 'd' }, () => { delete files['d/x.txt']; delete files['d/s/y.txt']; });
  const { id, changes } = turn.result();
  assert.equal(changes, 4);
  await undo(call, id);
  assert.equal(JSON.stringify(Object.entries(files).sort()), JSON.stringify(Object.entries(was).sort()));
  assert.equal(canUndo(id), false);
  assert.equal([...kept.keys()].join(), 'fundo');
});

test('a file changed since then is never overwritten', async () => {
  const files = { 'a.txt': 'one' };
  const call = disk(files);
  const turn = begin(call);
  await change(turn, 'write', { path: 'a.txt' }, () => { files['a.txt'] = 'two'; });
  files['a.txt'] = 'mine';
  let said = '';
  await undo(call, turn.result().id).catch((e) => { said = e.message; });
  assert.equal(said, 'a.txt was changed since. Nothing was undone.');
  assert.equal(files['a.txt'], 'mine');
});

test('a moved file the user edited afterwards is not taken back', async () => {
  const files = { 'a.txt': 'one' };
  const call = disk(files);
  const turn = begin(call);
  await change(turn, 'move', { from: 'a.txt', to: 'b.txt' }, () => { files['b.txt'] = 'one'; delete files['a.txt']; });
  files['b.txt'] = 'mine';
  let said = '';
  await undo(call, turn.result().id).catch((e) => { said = e.message; });
  assert.equal(said, 'b.txt was changed since. Nothing was undone.');
});

test('what cannot be kept says so, and a failed change leaves nothing to undo', async () => {
  const many = Object.fromEntries(Array.from({ length: 400 }, (_, i) => [`d/${i}`, 'x']));
  assert.equal(await begin(disk(many)).before('delete', { path: 'd' }), null);
  const turn = begin(disk({ 'a.txt': 'one' }));
  await (await turn.before('edit', { path: 'a.txt' })).drop();
  assert.equal(turn.result(), null);
});
