# Components

Every class the runtime ships in `components.css`, `base.css` and the type scale. Each line is one example. Compose these; do not restyle them. Modifiers are attributes or extra classes.

More classes in `references/components/screens.md`: read it for lists and cells (`.bb-group`, `.bb-cell`), cards, hero, empty and skeleton states, bars, pages and the tab bar, sheets, dialogs, toasts, alerts, inputs, component hook properties (`--bb-min`, `--bb-cols`...) and motion attributes.

## Layout (base.css)

- `.bb-app`: the page root, as tall as the screen above the keyboard. Bars and `.bb-scroll` are its direct children. `<div class="bb-app">...</div>`
- `.bb-scroll`: the scrolling region. `<main class="bb-scroll">...</main>`
- `.bb-stack`: vertical stack with the standard gap. `<div class="bb-stack"><p class="bb-body">A</p><p class="bb-body">B</p></div>`
- `.bb-cluster`: wrapping row with gap. `<div class="bb-cluster"><button class="bb-btn">Save</button><button class="bb-btn bb-btn-ghost">Cancel</button></div>`
- `.bb-grid`: auto-fit grid of tiles; columns are at least `--bb-min` wide (default 12rem: one column on a phone, set `--bb-min: 8rem` in app.css for two). `<div class="bb-grid"><div class="bb-tile">...</div></div>`
- `.bb-sidebar`: side panel plus main, wraps on narrow screens. `<div class="bb-sidebar"><nav>...</nav><article>...</article></div>`
- `.bb-switcher`: row that becomes a column below `--bb-min`. `<div class="bb-switcher">...</div>`
- `.bb-center`: centred column with a measure. `<main class="bb-scroll bb-center">...</main>`
- `.bb-cover`: full-height column with the middle child centred (the non-scrolling instrument screen, see recipes). `<div class="bb-cover"><p class="bb-labelMono">Step 1</p><section>...</section><div>...</div></div>`
- `.bb-safe-top`, `.bb-safe-bottom`, `.bb-safe-inline`: safe-area padding. `<header class="bb-topbar bb-safe-top">`
- `.bb-truncate`: one line, ellipsis. `<span class="bb-truncate">Very long title</span>`
- `.bb-visually-hidden`: screen-reader text. `<span class="bb-visually-hidden">Opens in a sheet</span>`
- `[hidden]`: always display none, whatever class the element has (reset layer). `<div class="bb-stack" hidden>...</div>`
- `.hidden`: display none. `<div class="hidden">...</div>`

## Type (type classes, one per scale step)

- `.bb-largeTitle`: page title in a large-title page. `<h1 class="bb-largeTitle">Settings</h1>`
- `.bb-title1`: section hero or big heading. `<h2 class="bb-title1">Today</h2>`
- `.bb-title2`: card or hero title. `<h2 class="bb-title2">Trip plan</h2>`
- `.bb-title3`: dialog or sheet title. `<h2 class="bb-title3">Share</h2>`
- `.bb-headline`: row title, strong label. `<p class="bb-headline">Notifications</p>`
- `.bb-body`: default reading text. `<p class="bb-body">Edited today.</p>`
- `.bb-callout`: emphasised body. `<p class="bb-callout">Your storage is full.</p>`
- `.bb-subhead`: secondary line, row values. `<span class="bb-subhead">On</span>`
- `.bb-footnote`: small helper text. `<p class="bb-footnote">Changes apply at once.</p>`
- `.bb-caption`: smallest reading size. `<span class="bb-caption">3 of 4</span>`
- `.bb-mono`: Geist Mono at footnote size for ids, paths and logs; `data-wrap` adds pre-wrap. `<pre class="bb-mono" data-wrap>2026-11-20 ok</pre>`
- `.bb-labelMono`: uppercase micro-label, tracked. `<h2 class="bb-labelMono">Connections</h2>`

## Numerals and tiles

- `<bb-number value="128">`: Doto digits that flip when `value` changes. `<bb-number value="98"></bb-number>`
- `.bb-tile-value`: static Doto number, for tiles and steppers. `<span class="bb-tile-value">8412</span>`
- `.bb-tile`: glanceable card with a label, a number and an optional sparkline. `<div class="bb-tile"><span class="bb-labelMono">Steps</span><span class="bb-tile-value">8412</span></div>`
- `.bb-tile > svg`: sparkline inside a tile (stroke `label-2`). `<svg viewBox="0 0 100 32" preserveAspectRatio="none"><path d="M0 26 L50 12 L100 4" /></svg>`

## Icons

- `<bb-icon name="...">`: Lucide icon from the sprite, `currentColor`, `aria-hidden` by default. `<bb-icon name="share-2" aria-hidden="true"></bb-icon>`
- `.bb-icon`: an inline SVG icon with the same stroke rules. `<svg class="bb-icon" viewBox="0 0 24 24"><path d="M5 12h14" /></svg>` (prefer `<bb-icon>`)
- `.bb-tile-icon`: 2rem tinted square behind a row icon. `<span class="bb-tile-icon"><bb-icon name="wifi" aria-hidden="true"></bb-icon></span>`
- `.bb-chevron`: disclosure chevron, tertiary label. `<bb-icon class="bb-chevron" name="chevron-right" aria-hidden="true"></bb-icon>`

## Buttons

- `.bb-btn`: default secondary button (fill, label text). `<button class="bb-btn" type="button">Edit</button>`
- `.bb-btn[data-primary]` or `.bb-btn-primary`: the one accent action per screen. `<button class="bb-btn" data-primary type="button">Save</button>`
- `.bb-btn[data-tone="destructive"]`: secondary button with `--bb-error` label and icon. Never primary; keep text beside the icon. `<button class="bb-btn" data-tone="destructive" type="button"><bb-icon name="trash-2" aria-hidden="true"></bb-icon>Delete</button>`
- `.bb-btn-secondary`: explicit alias for the default. `<button class="bb-btn bb-btn-secondary" type="button">Edit</button>`
- `.bb-btn-ghost` (or `.bb-ghost`): no fill, label text. `<button class="bb-btn bb-btn-ghost" type="button">Cancel</button>`
- `.bb-btn-outline`: hairline ring, no fill. `<button class="bb-btn bb-btn-outline" type="button">Details</button>`
- `.bb-btn-soft`: quiet filled, for toolbars. `<button class="bb-btn bb-btn-soft" type="button">Copy</button>`
- `.bb-btn-link`: looks like a link, label colour, underlined. `<button class="bb-btn bb-btn-link" type="button">I have an account</button>`
- `.bb-btn-lg`: taller, for onboarding and sheets. `<button class="bb-btn bb-btn-lg" data-primary type="button">Get started</button>`
- `.bb-btn-sm`, `.bb-btn-xs`: dense sizes. Avoid on touch screens. `<button class="bb-btn bb-btn-sm" type="button">Undo</button>`
- `:disabled` or `aria-disabled="true"`: dimmed, no press. `<button class="bb-btn" type="button" disabled>Send</button>`
- `.bb-fab[data-float]`: pins the FAB bottom-trailing over the content (fixed, safe-area aware). Give the page bottom padding of `calc(var(--bb-tap) + 3 * var(--bb-space-m))` so the last row clears it. Without `data-float` the FAB is an inline button.
- `.bb-fab`: round icon button. Add `data-primary` for the accent. `<button class="bb-fab" data-primary type="button" aria-label="Add"><bb-icon name="plus" aria-hidden="true"></bb-icon></button>`

## Switch, checkbox, segmented, chip, stepper

- `.bb-switch` (or `.bb-toggle`): real styled switch, a checkbox with `role="switch"`. `<input class="bb-switch" type="checkbox" role="switch" checked aria-label="Wi-Fi" />`
- `.bb-checkbox`: checkbox tinted with the label colour. `<input class="bb-checkbox" type="checkbox" aria-label="Agree" />`
- `.bb-segmented`: capsule of mutually exclusive buttons. Selected = `aria-selected="true"` (or `aria-pressed`). `<div class="bb-segmented" role="tablist"><button role="tab" aria-selected="true">Day</button><button role="tab" aria-selected="false">Week</button></div>`
- `.bb-chip`: selectable pill. Selected = `aria-pressed="true"`. `<button class="bb-chip" type="button" aria-pressed="true">Shuffle</button>`
- `.bb-stepper`: fill capsule with − and + buttons around a value. `<div class="bb-stepper"><button type="button" aria-label="Decrease"><bb-icon name="minus" aria-hidden="true"></bb-icon></button><output class="bb-tile-value">3</output><button type="button" aria-label="Increase"><bb-icon name="plus" aria-hidden="true"></bb-icon></button></div>`

## Sliders and progress

- `.bb-slider`: range input, label-coloured fill. Set its position with `--bb-value` from JS if you need the fill to follow. `<input class="bb-slider" type="range" min="0" max="100" value="40" aria-label="Position" />`
- `.bb-slider[data-live]`: fill in the accent (recording, live signal). `<input class="bb-slider" type="range" data-live aria-label="Level" />`
- `.bb-progress`: thin bar. Fill width comes from `--bb-value` (set from JS). `<div class="bb-progress" role="progressbar" aria-label="Storage"></div>`
- `.bb-progress[data-live]`: accent fill. `<div class="bb-progress" data-live role="progressbar" aria-label="Recording"></div>`
- `.bb-meter`: gauge or HUD bar (health, level, signal). The child fills by `transform: scaleX()` from the start edge, so it is cheap to update every frame and eases with the snappy spring. Set `--bb-level` (0 to 1) on the meter from JS: `meter.style.setProperty('--bb-level', hp / 100)`. Tone: `data-tone="success|warning|error"` (default label colour; use the tone to say what the bar means, such as `success` for your health and `error` for the enemy's), `data-live` for accent. Put `role="meter"` with `aria-valuenow` and a label on it. `<div class="bb-meter" data-tone="success" role="meter" aria-label="Health" aria-valuemin="0" aria-valuemax="100" aria-valuenow="80"><div></div></div>`. Do not animate `width` or `inline-size` for a bar.
- `.bb-progress[data-segments]`: stepped bar. The count comes from `data-segs`, which JS copies to `--bb-segs` (as the gallery does). `<div class="bb-progress" data-segments role="progressbar" aria-label="Setup"></div>`
