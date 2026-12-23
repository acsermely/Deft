# Runtime JS API

Signatures for `/_barebone/v1/*.js`, checked against the source. Import from the module that owns the name, or from `/_barebone/v1/index.js` (it has everything except `bridge.js`). After `import '/_barebone/v1/motion.js'` the globals `bb.toast`, `bb.dialog`, `bb.confirm`, `bb.prompt`, `bb.haptic` and `bb.enter` exist.

## dom.js: `html`, `render`, `repeat`, `ref`, `classes`

```js
import { html, render, repeat, ref, classes } from '/_barebone/v1/dom.js';
const box = ref();
const row = (c) => html`<button type="button" class=${classes({ 'bb-cell': 1, sel: c.on })} @click=${() => open(c.id)}>${c.name}</button>`;
const view = () => html`<div class="bb-group" ref=${box}>${repeat(items, (c) => c.id, row)}</div>`;
render(document.getElementById('list'), view);   // a function view re-renders when signals it reads change
```

- `` html`...` `` returns a template. Values may be strings, numbers, templates, arrays of these, DOM nodes, or `null`/`false` (nothing). Text is always escaped; there is no raw HTML.
- Attribute bindings, one per attribute, the placeholder must be the whole value (`class="a ${b}"` does not work; use `classes()`): `name=${v}` sets the attribute (`null`/`false` removes it), `.prop=${v}` sets a property, `?attr=${bool}` toggles a boolean attribute, `@event=${fn}` adds a listener, `ref=${r}` stores the element in `r.current`, `style=${'a:b'}` or `style=${{ marginTop: '4px' }}`. `href`/`src`/`action` values starting with `javascript:` (or `data:`, except image `src`) become `#`.
- `repeat(items, keyFn, tpl)`: `tpl(item, index)` returns a template. `keyFn(item)` is accepted for readability and ignored: there is no keyed diffing. `items` may be null.
- `render(el, view)`: `view` is a template (painted once, returns a no-op) or a function returning a template (re-run by an effect; returns `dispose`). Each paint replaces all children of `el`, so listeners added by hand to inner nodes are lost: use `@event` bindings, or delegate from `el` with `on()`. Focus (by element `id`, with caret), `el.scrollTop` and the scroll of `.bb-scroll` children with an `id` are restored.
- `classes({ a: true, b: false })` returns `'a'`. `ref()` returns `{ current, set }`.

### Keeping the screen in step with the data

Nothing repaints by itself when a plain variable, array or object changes. Pick one way per app:

- **Signals (the default).** Keep the data in `signal()` or `store()` and pass `render` a function. Every list that shows it follows, open sheets included. Assign a new value; changing it in place repaints nothing.

```js
const chats = store('chats', [], { version: 1 });
render(document.getElementById('history'), () => html`${repeat(chats.value, (c) => c.id, row)}`);
const drop = (id) => { chats.value = chats.value.filter((c) => c.id !== id); };   // not chats.value.splice(...)
```

- **Your own state with a change notifier.** Then every view, sheet and dialog that can be open while the data changes must subscribe to it. A sheet painted only when it opens keeps showing deleted and renamed rows.
- After every add, edit and delete, check the list the user is looking at, not only the screen behind it.
- A paint replaces the elements. Do not repaint a slider or a drag target from its own `input` or pointer events: the drag ends. Put the parts that follow it in their own `render` target and leave the control alone.

## app.js: `dialog`, `confirm`, `prompt`, `toast`, `back`, `interval`, `frame`, `share`

```js
import { confirm, prompt, dialog, toast, back } from '/_barebone/v1/app.js';
if (await confirm('Delete Ada?', { destructive: true, ok: 'Delete' })) remove();   // Promise<boolean>
const name = await prompt('New name', { value: file.name, ok: 'Rename' });          // Promise<string | null>
const pick = await dialog({ title: 'Sort by', body: 'Choose an order.',
  actions: [{ label: 'Name', value: 'name', primary: true }, { label: 'Date', value: 'date' }] });   // the clicked value, or false
toast('Saved', { tone: 'success', ms: 3200, action: { label: 'Undo', run: undo } });   // tone: 'success' | 'error'; one at a time
const off = back(() => (sheetOpen ? (closeSheet(), true) : false));   // return true to consume Back; off() restores
```

- `confirm(message, { title, ok, destructive })`: Cancel and an OK button. `destructive: true` gives OK the error tone and no accent fill. Use it before deleting data. Esc or Cancel resolves `false`.
- `prompt(label, { value, ok })`: a dialog with one text input and a form submit. Cancel or Esc resolves `null`; an empty string is returned as `''`.
- `dialog({ title, body, actions })`: modal with text and buttons only (no input). Each action is `{ label, value, primary, tone }`; `tone: 'destructive'` tints the label. Resolves the clicked `value`, or `false` on Esc. Dialogs remove themselves from the page after closing.
- `back(fn)`: the replacement for `window.__bareboneOnBack = fn`. Android Back (hardware, gesture, toolbar) calls the newest handler first; it must return exactly `true` to consume Back. Any other value falls through to the previous handler, and finally leaves the app. `back()` returns `off()`, which restores the previous one. `routes()` registers one itself.
- `interval(fn, ms)` and `frame(fn)` skip ticks while the page is hidden and return a stop function.
- `share({ url, title, text })` uses the Web Share API, else copies `url`.

## route.js: `routes`, `go`, `current`, `link`, `morph`

```js
import { routes, go, link } from '/_barebone/v1/route.js';
routes({
  '/': () => html`<a href=${link('/note/7')}>Open</a>`,
  '/note/:id': ({ id }) => html`<button @click=${() => go('/')}>Back</button> ${id}`,
}, document.getElementById('app'));
```

- Hash routes. `:name` captures a path segment (decoded); a `?query` part is ignored when matching. A view receives the captures and returns a template. Changing routes re-renders the whole root inside a view transition (`morph`); while a route is shown, its view also re-renders (no transition) when a signal it reads changes, like a function view passed to `render`. So write the view from signals (`${unit.value}`, `${measuring.value ? stop : start}`) instead of patching the DOM by id. A view must not write a signal it reads.
- `go('/x')` sets `location.hash`. `link('/x')` returns `'#/x'`. `current` is a signal holding the hash path. `routes()` returns a dispose function and makes Back return to `/` before leaving the app.
- Every route is its own screen for FL630, but lint cannot see that (see `references/lint.md`).

## Others

- `signal(v)`, `computed(fn)`, `effect(fn)`, `batch(fn)`, `untracked(fn)` (core.js): read and write `.value`; effects re-run when a signal they read changes.
- `on(target, type, selector?, fn)` (events.js): delegated listener, `fn(event, matchedElement)`; returns an off function. `scope()` collects `on`, `interval` and `effect` and disposes them together.
- `store(key, init, { version, migrate })` (store.js): a signal saved to localStorage 250 ms after a change.
- `ready()`, `call(method, args)`, `on(event, fn)`, `has(prefix)`, `supports(id)`, `capabilities()`, `inLauncher()` (bridge.js): see `docs_read path=js-bridge`. `call` rejects with `name: 'UnavailableError'`, `code: 'bridge_not_ready'` outside the launcher. `supports(id)` is true when this build and platform have that capability, method or event (false before `ready`); `capabilities()` resolves with `[{id, state}]`. `inLauncher()` is true when the host bridge exists (use it for a page with no capabilities, or to pick a demo path); `has('android.sms')` is true when a granted method equals or starts with that prefix; it says only what is granted now, so do not gate a feature on it (use `supports(id)`). Both replace `if (!window.barebone)` without FL200.
- `bb.enter(el, kind?)`: replay the enter stagger on `el`'s children, for lists filled after load.
