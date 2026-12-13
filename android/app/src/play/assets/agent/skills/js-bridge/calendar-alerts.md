<!-- GENERATED from android/app/bridge/js-bridge/calendar-alerts.md. Do not edit. -->
# JS bridge: calendar, alarms, notifications, tiles, widgets, shortcuts

<!-- generated:methods -->
Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.

- `calendar.read` (high): Read calendar.
  - `calendar.listCalendars` `{}` → `{id, name}[]`
  - `calendar.listEvents` `{start: number, end: number, calendarId?: string|number, limit?: number}` → `{eventId, title, dtStart, dtEnd, calendarId, description}[]`
- `calendar.write` (high): Change calendar.
  - `calendar.create` `{calendarId: string|number, title, dtStart: number, dtEnd: number, description?}` → `{eventId}`
  - `calendar.update` `{eventId: string|number, title?, dtStart?: number, dtEnd?: number, description?}` → `{eventId}`
  - `calendar.delete` `{eventId: string|number}`
- `alarms` (medium): Schedule reminders.
  - `alarms.schedule` `{triggerAt: number, title, body, url?}` → `{id, exact, warning?}`
  - `alarms.cancel` `{id}`
  - `alarms.list` `{}` → `{id, triggerAt, title, body, url?}[]`
  - event `alarms.fired` `{id, title, body, url?, triggerAt: number}`
- `notifications.post` (medium): Post notifications with channels, actions and replies.
  - `notify.post` `{title, body, id?, channel?, url?, actions?: {id, title, open?}[], reply?: {actionId?, label?, title?}, progress?: {value?, max?, indeterminate?}, ongoing?: boolean, silent?: boolean, group?, image?}` → `{id}`
  - `notify.update` `{id, title, body, channel?, url?, actions?: {id, title, open?}[], reply?: {actionId?, label?, title?}, progress?: {value?, max?, indeterminate?}, ongoing?: boolean, silent?: boolean, group?, image?}` → `{id}`
  - `notify.cancel` `{id}`
  - `notify.list` `{}` → `string[]`
  - `notify.createChannel` `{id, name, importance?, description?}`
  - `notify.deleteChannel` `{id}`
  - `notify.listChannels` `{}` → `{id, name}[]`
  - event `notify.action` `{id, action, reply?}`
- `tiles` (low): Quick Settings tile.
  - `tiles.request` `{label}` → `{slot, added}`
  - `tiles.update` `{label?, subtitle?, active?: boolean, open?: boolean}`
  - `tiles.release` `{}`
  - event `tile.clicked` `{active: boolean}`
- `widgets` (low): Home screen widget cards.
  - `widgets.update` `{title, id?, text?, value?, url?}`
  - `widgets.remove` `{id?}`
  - `widgets.list` `{}` → `{id, title}[]`
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

- calendar: times are epoch ms; `listEvents` gives at most 100 instances between `start` and `end`.
- alarms: `schedule` `triggerAt` is epoch ms and `url` same origin; it fires even if the app is closed (`exact` false means Android allowed only an inexact alarm)
- notify (`notifications.post`): `post` (`image` is base64; at most 3 `actions`) and `update` (same, `id` required). Channels show under the app's name in Android settings: `createChannel` `importance` is `min`, `low`, `default` or `high`. Taps, buttons, inline replies and dismissals arrive as `notify.action`, `action` being `tap`, `dismiss` or the button's id (queued if the app is closed; `open: true` buttons open the app first).
- tiles (`tiles`): `request` asks Android to add a Quick Settings tile. Taps arrive as `tile.clicked`; if the app is closed (or `open` is set) the tap opens it.
- widgets (`widgets`): `update` shows a card on the Home screen (max 3 per app; tap opens the app at `url`).
- shortcuts: manifest `"shortcuts": [{id, name, url}]` (max 8, `url` a same-origin path like `./#new`). Long-press the app on Home to use them.
