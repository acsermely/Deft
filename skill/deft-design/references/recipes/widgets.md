# Recipe: a home widget card with live data

Use when the user wants a value on the home screen that changes: a feed, a count, a reading. The home screen is a native list; an app puts a card above it with `widgets.update` (capability `widgets`). The card shows `title`, an optional big `value` (16 characters) and `text` (120), and a tap opens the app at `url`. The app sends the card when it runs: when it is opened, and from a periodic background run if the value must stay fresh while it is closed.

## 1. Where does the data come from?

- **Phone data** (steps, battery, memory, storage, temperature status): **no network**. Declare the capability (`sensors` for steps, `system.stats` for device figures) and read it with `call()`. Skip steps 2 and 4. Read `skill.read name=js-bridge/device` for the exact fields.
- **Web data** (a public feed, a price, a weather value): continue at step 2.
- A card can show both. Each value follows its own branch.

## 2. Find the source (web data only)

`web.fetch` a public, machine-readable endpoint (JSON preferred; RSS, Atom and XML work, see step 7). Prefer one without a key. If it needs a key, ask the user first and never write a key into a file.

`web.fetch` is off until the user allows web reading. Then the call becomes an Apply card ("Turn on Let the agent read the web, then GET <url>") and your turn waits:
- The user taps Apply: the call runs and the setting turns on. Carry on.
- The result is `rejected by user`: do not retry. Say the feed cannot be read this way, and ask for another source or a pasted sample.

## 3. Declare the capability and the origin

`manifest.json`:

```json
{ "deft": 1, "id": "<slug>", "name": "<Name>", "version": "0.1.0", "profile": "myapp", "start_url": "./index.html",
  "capabilities": [{ "id": "widgets", "reason": "Shows the latest value on the home screen" }],
  "network": ["https://<feed-host>"] }
```

- **`network`** lists the feed's origin (`https://host`, no path). `net.fetch` needs **no capability**: the listed origin is the whole permission. The user allows it on the consent sheet; until then `net.fetch` gives `not_granted`.
- **Do not declare `net.user`** for a feed. It only adds servers the user types. `net.open` (any https origin, high risk) is not needed for a feed.
- **`capabilities`**: `widgets` for the card, plus phone data (`sensors`, `system.stats`) when used, each with a `reason` of 10 to 140 characters. The consent screen asks for them.

## 4. Fetch on view (web data)

In `main.js`: `call('net.fetch', {url, as: 'json'})` when the app loads and when `visibilitychange` shows it, only if the cache is older than the interval (15 min is a fair default). Then send the card (step 9). `net.fetch` resolves for any HTTP status, with `{status, headers, body, url}`. Check `res.status === 200` yourself.

## 5. Phone data (no network)

```js
import { ready, call } from '/_deft/v1/bridge.js';
await ready();
const steps = await call('sensors.stepsToday');   // {today, days: [{date, steps}]}
const device = await call('system.stats');        // battery.level, battery.tempC, thermal.status, memory, storage
```

- **Steps:** the history starts at the first call, so earlier days show 0. The card must say so (for example "History starts today"), and the reply to the user must too.
- **Permission:** a background run cannot show the OS prompt. If a call rejects with `os_permission_missing`, send a card whose text says "Open the app to allow activity access"; the app's own page asks.
- **Live sensor readings** (light, a sensor stream) do not fit a card: `sensors.subscribe` needs the app on screen.

## 6. Live gauges (system.stats)

A gauge inside the app that moves refreshes on a timer and pauses while hidden:

```js
let timer;
async function tick() { await ready(); paint(await call('system.stats')); }
function start() { clearInterval(timer); timer = setInterval(tick, 5000); tick(); }
document.addEventListener('visibilitychange', () => (document.hidden ? clearInterval(timer) : start()));
start();
```

- The interval is **5000 ms or more** (a shorter one is lint FL635). `system.stats` allows one call a second per app.
- Never a `requestAnimationFrame` loop (FL634 is an error).
- A feed or step total does not need a timer: refresh on view (step 4) and every 15 minutes or more.
- The card is not a gauge: send it when the value changes, not on every tick.

## 7. XML, Atom, RSS

Call `net.fetch` with `as: 'text'` (the default, so `as` can be left out). Then parse the body with `DOMParser` (`templates/widget-main.js` has a `readXml(text)` helper that throws on a parser error; copy it).

```js
const res = await call('net.fetch', { url: FEED });
if (res.status !== 200) throw new Error('HTTP ' + res.status);
const doc = readXml(res.body);
const title = doc.querySelector('item > title, entry > title')?.textContent?.trim();
if (!title) throw new Error('unexpected feed shape');   // an error state, not a blank value
```

RSS puts items under `item`; Atom under `entry`. `web.fetch` returns the XML as text (only HTML is stripped), so read the feed there first and write the selector from what you see.

## 8. Cache with `store()`

`store('feed', init)` from `/_deft/v1/store.js`. Raw `localStorage` is FL403. Paint the cached value first, then refresh.

## 9. Send the card

```js
await call('widgets.update', { id: 'main', title: 'Bitcoin', value: '$61,240', text: 'Updated 10:42', url: './index.html' });
```

- One `id` per card (default one card per app); `widgets.update` again with the same `id` replaces it, `widgets.remove {id}` takes it away.
- **States** in the text: never loaded ("Open to load"), ok ("Updated 10:42"), stale (old value, "Updated yesterday"), error (cached value, "Could not refresh"). Never send a blank value.
- The app shows the same value on its own `index.html`, a real screen, not a blank page. `apps.create` writes `index.html`; build on it.

## 10. Keep it fresh while closed (optional)

A periodic background run (`background` with a `periodic` trigger, capability `background`) fetches and calls `widgets.update`. Read `skill.read name=js-bridge/background` first.

## 11. Create and verify

1. **Create with purpose.** From Home: `apps.create slug=<slug> purpose="widget"` (no `prompt`).
2. **Write the files** with `files.write` under `local/<slug>/`: `manifest.json`, `index.html`, `main.js` (and `app.css` if you use it).
3. **Verify.** `apps.verify` with `steps` that check the card call (fake `net.fetch` in `bridge`), and runs `net.fetch` through the declared origins (the user is asked first if the web setting is off). Fix every error and warning.
4. After Apply the user opens the app once to allow its capabilities and origins; the card appears then. Tell them so. Never grant for them.

**Cost.** Refresh on view is the default and costs about one radio wake a day per card. A periodic background run (`background` with `periodic`) only when the user wants alerts or always-fresh data: 60 minutes or more. Each run costs 40 to 50 MB on a low-end phone. Alerts use `notifications.post` from that run.

**Limits.** `net.fetch`: https only, 2 MB a response, 15 s, 60 calls a minute per app. Keep one `main.js` under 80 lines (FL502).
