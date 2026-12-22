# Components: lists, cards, bars, sheets, inputs, hooks

## Lists, cells and groups

- `.bb-group`: grouped inset card that holds `.bb-cell` rows. `<div class="bb-group" data-bb-enter="rise">...</div>`
- `.bb-cell`: a row with leading tile, title and subtitle, trailing value, chevron or switch. `<div class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Storage</span></span><span class="bb-subhead bb-cell-value">12 GB</span></div>`
- `a.bb-cell[href]`: tappable row, press scale and haptic. `<a class="bb-cell" href="#wifi">...</a>`
- `button.bb-cell`: tappable row that runs an action (reset: full width, no border, transparent, start-aligned). `<button class="bb-cell" type="button" data-bb-press>...</button>`
- `.bb-cell-body`: title and subtitle column. `<span class="bb-cell-body"><span class="bb-body bb-cell-title">Wi-Fi</span><span class="bb-footnote bb-cell-sub">Home</span></span>`
- `.bb-cell-title`, `.bb-cell-sub`, `.bb-cell-value`: row text parts. `<span class="bb-subhead bb-cell-value">On</span>`
- `.bb-cell` with a trailing control (`.bb-switch`, `.bb-slider`, `.bb-stepper`, a button): use `<div class="bb-cell">` or `<label class="bb-cell">`, not `a` or `button`. `<div class="bb-cell"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Wi-Fi only</span></span><input class="bb-switch" type="checkbox" role="switch" aria-label="Wi-Fi only" /></div>`
- `.bb-row`, `.bb-row[href]`: the same row outside a group (no inset card). `<a class="bb-row" href="#item">...</a>`
- `.bb-menu`: popover menu of tappable rows. `<div class="bb-menu" popover><button>Rename</button></div>`

## Cards, hero, empty and skeleton

- `.bb-card`: grouped surface with padding and an inner radius. `<article class="bb-card"><h2 class="bb-title2">Title</h2><p class="bb-body">Body</p></article>`
- `.bb-card-body`: padded body inside a card. `<div class="bb-card-body">...</div>`
- `.bb-card-actions`: wrapping button row at the bottom of a card. `<div class="bb-card-actions"><button class="bb-btn" data-primary type="button">Save</button></div>`
- `.bb-hero`: media header with a scrim; text sits on the scrim. Put an `<img alt="...">` as the first child for art. `<div class="bb-hero"><div class="bb-hero-body"><span class="bb-labelMono">Now playing</span><h1 class="bb-title1">Night Drive</h1></div></div>`
- `.bb-media-grid`: square tiles, `object-fit: cover`, radius concentric with the grid, 3 columns (`--bb-cols` in app.css). `<div class="bb-media-grid"><figure><img alt="" src="a.jpg"><figcaption class="bb-caption">a.jpg</figcaption></figure></div>`
- `.bb-hero-body`: the text block inside a hero. `<div class="bb-hero-body">...</div>`
- `.bb-empty`: icon, title, body and an action when there is nothing to show. `<div class="bb-empty"><bb-icon name="calendar" aria-hidden="true"></bb-icon><h3 class="bb-title3">Nothing here yet</h3><p class="bb-subhead">Add an event to see it here.</p><button class="bb-btn" data-primary type="button">Add event</button></div>`
- `.bb-skeleton`: loading placeholder with a shimmer. `<div class="bb-skeleton"></div>`
- `.bb-badge`: small pill, or a dot when empty. Accent. `<span class="bb-badge">New</span>` or `<span class="bb-badge" aria-label="unread"></span>`

## Bars, pages and the tab bar

- `.bb-page`: a screen with its own padding and background. `<section class="bb-page" data-large-title><h1 class="bb-largeTitle">Notes</h1>...</section>`
- `.bb-page[data-large-title]`: the title collapses on scroll where the browser supports scroll timelines. `<section class="bb-page" data-large-title>...</section>`
- `.bb-topbar`: sticky top bar with glass material and safe-area padding. `<header class="bb-topbar"><button class="bb-btn bb-btn-ghost" aria-label="Back">...</button><h1 class="bb-headline">Title</h1></header>`
- `.bb-appbar`: same material as `.bb-topbar` for an app bar. `<header class="bb-appbar">...</header>`
- `.bb-bar`: sticky glass bar inside a page. `<header class="bb-bar"><span class="bb-headline">Inbox</span></header>`
- `.bb-toolbar`: sticky glass toolbar, usually at the bottom of a screen. `<div class="bb-toolbar">...</div>`
- `.bb-tabbar`: floating capsule tab bar, sticky at the bottom. Children may be links or buttons: put `aria-current="page"` (or `aria-selected="true"`) on the current one; a `<button>` tab switching in-page sections needs no extra CSS. With `.bb-app > .bb-scroll` as the sibling above it, the bar sits at the bottom of a short screen. The dot under it is the accent. `<nav class="bb-tabbar" aria-label="Sections"><a href="#home" aria-current="page"><bb-icon name="house" aria-hidden="true"></bb-icon><span>Home</span></a></nav>`
- `.bb-tabs`, `.bb-tab`: underline tabs. Selected = `aria-selected="true"`. `<div class="bb-tabs" role="tablist"><button class="bb-tab" role="tab" aria-selected="true">Today</button></div>`

## Sheets, dialogs, toasts

- `dialog.bb-dialog`: centred elevated dialog. Open with `showModal()`. Close with a `data-close` button. `<dialog class="bb-dialog" aria-labelledby="t"><h2 class="bb-title3" id="t">Delete?</h2><div class="bb-card-actions"><button class="bb-btn" type="button" data-close>Cancel</button></div></dialog>`
- `dialog.bb-dialog.bb-fullscreen`: a full-screen modal such as a call screen or takeover. Edge to edge, safe-area padding, centred `.bb-stack` child; open with `showModal()` (this also gives focus containment and safe-area padding for a game lobby, pairing screen or takeover that sits over a canvas: a hand-made `position: fixed; inset: 0` overlay has neither); close it with `close()`, not `hidden`; prevent Esc with a `cancel` listener (`ev.preventDefault()`) when it must stay up. `<dialog class="bb-dialog bb-fullscreen" aria-labelledby="who"><div class="bb-stack"><h2 class="bb-title1" id="who">Ada</h2><div class="bb-cluster"><button class="bb-btn" data-primary type="button">Answer</button></div></div></dialog>`
- `.bb-keypad`: 3-column grid of round digit keys (Geist numerals, `--bb-radius-full`), buttons as direct children. Give each key text or an `aria-label`. `<div class="bb-keypad"><button type="button">1</button><button type="button">2</button><button type="button">3</button></div>`
- `bb.confirm(message, { destructive, ok })` and `bb.prompt(label, { value })`: promise helpers for a yes/no and a one-line text input; no markup needed. `await bb.confirm('Delete Ada?', { destructive: true, ok: 'Delete' })`. Ask before every destructive action. Signatures in `references/runtime-api.md`.
- `dialog.bb-sheet`: bottom sheet with a grabber added automatically. Add `data-detents="medium large"` for drag detents; one value (`data-detents="large"`) opens at that height without snapping (use it for forms, so the fields are not squeezed into half the screen). `<dialog class="bb-sheet" data-detents="medium large" aria-labelledby="s">...</dialog>`
- `.bb-sheet-head`, `.bb-sheet-title`: the one sheet header, the first child of every `dialog.bb-sheet`: title left (title3 type), `Done` right, one tap-sized row. Never hand-write a sheet header or restyle it. `<dialog class="bb-sheet" data-detents="large" aria-labelledby="s"><header class="bb-sheet-head"><h2 class="bb-sheet-title" id="s">New event</h2><button class="bb-btn bb-btn-ghost" type="button" data-sheet-close>Done</button></header>...</dialog>`
- `[data-sheet-close]`: any element inside a sheet with it closes the sheet (handled by the runtime). A tap on the scrim closes every sheet too; do not add your own handlers.
- `dialog.bb-sheet[data-detent=large]`: set by the runtime; opaque at the large detent. Do not set it yourself.
- `[popover]` with `.bb-toast`: a toast. `bb.toast()` builds these for you. `<div class="bb-toast" popover>Saved</div>`
- `.bb-toast[data-tone="error"]`: error toast; the runtime adds a `!` mark. Use `bb.toast(text, { tone: "error" })`.
- `.bb-toast` with `data-tone`: `success`, `error` or none.

## Alerts and status

- `.bb-alert[data-tone="error"|"warning"|"success"|"info"]`: inline message with a tinted icon. Always include an icon and text. `<div class="bb-alert" data-tone="error" role="alert"><bb-icon name="circle-alert" aria-hidden="true"></bb-icon><span class="bb-body">Could not connect</span></div>`

## Inputs

- `.bb-input`: one-line field. Give it a `<label>` or `aria-label`. `<label class="bb-subhead" for="to">To</label><input id="to" class="bb-input" type="email" />`
- `.bb-select`: select menu. `<select class="bb-select" aria-label="Repeat"><option>Never</option></select>`
- `.bb-textarea`: multi-line field, resizes vertically. `<textarea class="bb-textarea" rows="4" aria-label="Notes"></textarea>`

## Component hook properties

Set these in your `app.css` layer on a component or its container; lint (FL614) accepts them. Any other `--bb-*` name is a token and must not be redefined.

- `--bb-min`: smallest column of `.bb-grid`, the width at which `.bb-switcher` stacks, the main-pane width of `.bb-sidebar`. `.stats { --bb-min: 8rem; }`
- `--bb-gap`, `--bb-density`: gap of `.bb-stack`, `.bb-cluster`, `.bb-grid`, `.bb-cover`; density scales type and gaps.
- `--bb-side`, `--bb-measure`: `.bb-sidebar` side width, `.bb-center` maximum width.
- `--bb-cols`: columns of `.bb-media-grid`.
- `--bb-pad`, `--bb-radius-outer`: padding and outer radius of `.bb-card`, `.bb-group`, `.bb-media-grid`; the inner radius follows (concentric).
- `--bb-value`: fill of `.bb-slider` and `.bb-progress` (a percentage, from JS). `--bb-segs`: segment count of `.bb-progress[data-segments]`.
- `--bb-level`: fill of `.bb-meter`, unitless 0 to 1 (from JS).

## Motion hooks (attributes, see motion.md)

- `data-bb-enter="rise|scale|fade"`: staged enter for the children of a group.
- `data-bb-press`: adds press scale and a light haptic to any element. `<button class="bb-btn" data-bb-press type="button">...</button>`
- `data-bb-morph="id"`: pairs two elements across a view transition.
- `data-live`: accent on slider, progress or tab bar signals (recording, live).
- `data-large-title`: on `.bb-page`, collapses the title on scroll.
- `data-primary`: marks the one accent button.
- `data-detents`: sheet detents, one or two of `medium large`. A `medium` sheet still grows to `large` when its content does not fit.
- `data-segments`, `data-segs`: stepped progress.

## Focus, links and text

- Links (`a`) are label-coloured and underlined automatically. Do not restyle them.
- Focus ring: 2px `--bb-label`, automatic on `:focus-visible`. Do not remove it.
