# JS bridge: calendar, alarms, notifications, tiles, widgets, shortcuts

<!-- generated:methods -->
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

- calendar: times are epoch ms; `listEvents` gives at most 100 instances between `start` and `end`.
- alarms: `schedule` `triggerAt` is epoch ms and `url` same origin; it fires even if the app is closed (`exact` false means Android allowed only an inexact alarm)
- notify (`notifications.post`): `post` (`image` is base64; at most 3 `actions`) and `update` (same, `id` required). Channels show under the app's name in Android settings: `createChannel` `importance` is `min`, `low`, `default` or `high`. Taps, buttons, inline replies and dismissals arrive as `notify.action`, `action` being `tap`, `dismiss` or the button's id (queued if the app is closed; `open: true` buttons open the app first).
- tiles (`tiles`): `request` asks Android to add a Quick Settings tile. Taps arrive as `tile.clicked`; if the app is closed (or `open` is set) the tap opens it.
- widgets (`widgets`): `update` shows a card on the Home screen (max 3 per app; tap opens the app at `url`).
- shortcuts: manifest `"shortcuts": [{id, name, url}]` (max 8, `url` a same-origin path like `./#new`). Long-press the app on Home to use them.
