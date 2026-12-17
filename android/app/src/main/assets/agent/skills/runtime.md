# Runtime `/_barebone/v1/`

Canvas code imports `/_barebone/v1/index.js`. Import `bridge.js` only from a my-app. Do not assign `innerHTML`.

## core.js
```js
import { signal, computed, effect } from '/_barebone/v1/core.js';
const n = signal(1);
const doubled = computed(() => n.value * 2);
effect(() => { document.title = String(doubled.value); });
```

## dom.js
```js
import { html, render } from '/_barebone/v1/dom.js';
render(document.querySelector('#app'), () => html`<input id="q" .value=${n.value} @input=${e => { n.value = e.target.value; }}>`);
```

## events.js
```js
import { scope } from '/_barebone/v1/events.js';
const screen = scope();
screen.on(document.body, 'click', 'button.save', () => {});
screen.dispose();
```

## store.js
```js
import { store } from '/_barebone/v1/store.js';
const notes = store('notes', [], { version: 1 });
```

## app.js
```js
import { back, toast } from '/_barebone/v1/app.js';
back(() => false);
toast('Saved');
```

## route.js
```js
import { html } from '/_barebone/v1/dom.js';
import { go, routes } from '/_barebone/v1/route.js';
routes({ '/': () => html`<button @click=${() => go('/edit')}>Edit</button>` }, document.querySelector('#app'));
```

## bridge.js
```js
import { call, has, ready } from '/_barebone/v1/bridge.js';
if (has('contacts.read')) { await ready(); await call('contacts.list', { limit: 20 }); }
```

## index.js
```js
import { html, render, signal, store } from '/_barebone/v1/index.js';
```


## test.js (unit tests, run by `apps.test`)
```js
// lib/packet.test.js
import { test, assert } from '/_barebone/v1/test.js';
import { encode, decode } from './packet.js';
test('header bytes', () => assert.bytes(encode({ type: 1, ttl: 7 }).slice(0, 3), '01 01 07'));
test('round trip', async () => {
  const msg = { type: 2, ttl: 3, text: 'hi' };
  assert.equal(await decode(encode(msg)), msg);
});
```
`assert(v, msg)`, `assert.equal` (deep, typed arrays too), `assert.notEqual`, `assert.bytes` (bytes or hex), `assert.throws(fn)`, `await assert.rejects(p)`. Only `*.test.js` files import it; app pages never do.

## CDN libraries
My-apps may import libraries straight from https CDN URLs. Read `skill.read name=cdn` first: there are rules about which URLs work.
