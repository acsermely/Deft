# Recipes: storage, shared state, long files

## Append-heavy data with store()

`store()` rewrites its whole value on every save (250 ms after a change). That is right for settings and lists of a few hundred small items. A value that only grows (a GPS track, a log, a history of thousands of rows) makes every save slower and can hit the storage quota. Choose one:

- Chunked keys: one store per chunk, a small index store for the chunk count. Only the open chunk is rewritten.

```js
const CHUNK = 200;
const meta = store('run.meta', { chunks: 1 }, { version: 1 });
const chunks = [];   // chunks[i] = store('run.' + i, [], { version: 1 })
const chunk = (i) => (chunks[i] ??= store('run.' + i, [], { version: 1 }));
export function add(point) {
  let box = chunk(meta.value.chunks - 1);
  if (box.value.length >= CHUNK) { meta.value = { chunks: meta.value.chunks + 1 }; box = chunk(meta.value.chunks - 1); }
  box.value = [...box.value, point];
}
export const all = () => Array.from({ length: meta.value.chunks }, (_, i) => chunk(i).value).flat();
```

- Or keep what the app has: IndexedDB (a store per row) has no FL403, and a raw `localStorage` track that is already capped (for example the last 5000 points) is a documented exception. Leave the FL403 warning, say in the report why, and do not rewrite it during a restyle.

## Modules that share state

Put the state in one module that exports the store (or a plain object); every module imports the same instance, because ES modules run once.

```js
// state.js: the single source of truth for the notes screens.
import { store } from '/_barebone/v1/store.js';
export const notes = store('notes', [], { version: 1 });
```

```js
// list.js
import { effect } from '/_barebone/v1/core.js';
import { notes } from './state.js';
effect(() => render(notes.value));   // re-runs when edit.js assigns notes.value = [...]
```

Assign a new array or object; never mutate in place. Pass elements into render functions instead of reaching for globals.

## Splitting a long main.js

Keep `main.js` to the import, the wiring of buttons and events, and calls into modules. Move rendering and pure helpers to a sibling module once a file holds more than one topic.

```js
// rows.js: renders result rows. Text is written with textContent only.
export function showRows(list, items, run) {
  list.replaceChildren();
  for (const item of items) {
    const row = document.createElement(item.onTap ? 'button' : 'div');
    row.className = 'bb-cell';
    // build the cell body here
    if (item.onTap) row.addEventListener('click', () => run(item.onTap));
    list.append(row);
  }
}
```

```js
// main.js: wiring only.
import '/_barebone/v1/motion.js';
import { showRows } from './rows.js';
document.getElementById('apps').addEventListener('click', async () => {
  showRows(document.getElementById('rows'), await loadApps(), run);
});
```

Pass in what the module needs (the list element, a `run` wrapper) rather than reaching for globals, so it can be tested. Every new file needs its own header comment (FL503), and one topic: split it when it grows hard to follow.
