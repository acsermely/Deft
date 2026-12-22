# Structure, type, icons, motion

Detail moved out of SKILL.md. Read the part you need.

## 2. Files and link order

Every app page links the runtime in this order. Lint (FL603) rejects any other order.

```html
<link rel="stylesheet" href="/_barebone/v1/base.css" />
<link rel="stylesheet" href="/_barebone/v1/tokens.css" />
<link rel="stylesheet" href="/_barebone/v1/components.css" />
<link rel="stylesheet" href="/_barebone/v1/theme.css" />
<link rel="stylesheet" href="./app.css" />  <!-- optional, last -->
```

- The page wraps everything in `<div class="bb-app">`. Scrolling content goes in `<main class="bb-scroll">`, a direct child.
- Preload the modules the page loads, in the `<head>` after the stylesheets. Without them each import level waits for the one above it (main.js, then motion.js, then app.js and its siblings). Every template and sample preloads the motion chain: `<link rel="modulepreload" href="/_barebone/v1/motion.js" />`, `app.js`, `elements.js`, `sheet.js`. Add every other module you import, directly or through another module (for example `dom.js`, `core.js`, `bridge.js`, `store.js`, and your own `./view.js`). Preload only what the page uses; lint does not check preloads (FL603 reads stylesheets only).
- `main.js` is a `//` header comment, then `import '/_barebone/v1/motion.js';` (FL503 wants the comment first). The import enables enter stagger, haptics, sheets, `<bb-number>`, `<bb-icon>` and `bb.toast`. Keep your own code below it under 80 lines (FL502); split into modules beyond that (example in `references/recipes/persistence.md`).
- `manifest.json`: example in `references/recipes/bridge.md`. Templates are single pages: copy them to `index.html`.
- `<html lang>` and `<meta viewport ... viewport-fit=cover>` are required.

## 3. Screen structure

- **Bars stay, the middle scrolls.** `.bb-app` is exactly as tall as the screen, and only `.bb-scroll` inside it scrolls. Put what must stay on screen beside it as direct children of `.bb-app`: a `.bb-topbar` before, a `.bb-tabbar` or a `.bb-bar` with a text box after (`templates/chat.html`). When the keyboard opens the launcher makes the page shorter, so the bars stay and the bottom one sits right above the keyboard: no `position: fixed`, no `visualViewport` code, no `100vh`. Pages do not scroll the window, so use the `.bb-scroll` element's `scrollTop`. A chat that shows its newest message keeps it in view with a `ResizeObserver` on the scroller.
- **Tab bar** (`.bb-tabbar`) only for 2 to 5 peer sections. One section or a drill-down flow: no tab bar. Use a `.bb-page` with a large title and, if it needs actions, a `.bb-toolbar`.
- **Single screen: no top bar.** `.bb-page[data-large-title]` with an `<h1 class="bb-largeTitle">` is the title. A toolbar only for actions that must stay visible while scrolling.
- **Lists: `.bb-group` holding `.bb-cell` rows.** Tappable rows are `a.bb-cell[href]` or `button.bb-cell`. Detail in `references/recipes/layout.md`.
- **Several equal actions:** one `data-primary` on the likely next step, or none. Never to fill a slot. Rule in `references/recipes/layout.md`.
- **Primary action placement.** Creating an item in a list or canvas (add note, new event): `.bb-fab[data-primary]`, bottom trailing. Acting on the content on screen (send, save, done): `data-primary` button in the top bar (compose form) or the toolbar. Never both a FAB and a toolbar primary on one screen.
- **Sheets and dialogs are their own screen.** Each `<dialog>` may hold its own single `data-primary`, separate from the page behind it (FL630 counts per dialog).
- **Persistence.** Use `store()`, never raw `localStorage` (FL403): `import { store } from '/_barebone/v1/store.js'; const notes = store('notes', [], { version: 1 });`. It returns a signal: read and assign `notes.value` (assign a new array or object, do not mutate). It saves 250 ms after a change and loads on start. Bump `version` and pass `migrate(old, v)` when the shape changes. Store and bridge APIs: `docs_read path=runtime` and `name=js-bridge` (they are part of your harness context). Modules share state through one `state.js` that exports the store. Data that only grows (tracks, logs, long histories) does not suit one store value: use chunked keys, or keep IndexedDB or a capped raw `localStorage` as a documented exception (see `references/recipes/persistence.md`).

## 5. Type

Use the type classes. Each one sets family, size, leading, weight and tracking together.

- `.bb-largeTitle` (page title), `.bb-title1`, `.bb-title2`, `.bb-title3`
- `.bb-headline`, `.bb-body`, `.bb-callout`, `.bb-subhead`
- `.bb-footnote`, `.bb-caption` (smallest reading size)
- `.bb-labelMono`: uppercase micro-labels only (section labels, tile labels). Never for sentences.
- `.bb-mono`: ids, paths and logs in Geist Mono (`data-wrap` for multi-line).

Numerals use Doto: `<bb-number value="128">` (flips digits when `value` changes; any text works, `-` for empty; details in `references/recipes/layout.md`) or `.bb-tile-value` for a static big number. Never set a font-family literal (FL611).

## 6. Icons

Use `<bb-icon name="chevron-right" aria-hidden="true"></bb-icon>`. Names come from the Lucide sprite (`chevron-right`, `arrow-left`, `plus`, `minus`, `x`, `check`, `search`, `settings`, `trash-2`, `delete` for backspace, `arrow-big-up` for shift, ...). The full list is `references/icons.md`; a name outside it draws nothing. Give a button with only an icon an `aria-label`.

Never use `‹ › ✕ ☰ + × ← →` as icon content (FL618). Use an icon.

## 7. Motion (behaviours, not keyframes)

- `data-bb-enter="rise|scale|fade"` on a group: children rise in once, 45 ms apart, when scrolled into view. Children added later to a group that already entered appear without animation: swap in a new container, or call `bb.enter(box)` (see `references/motion.md`).
- `data-bb-morph="id"` on two elements: they morph across a navigation (View Transition). Wrap the change in `morph(fn)` from `/_barebone/v1/route.js`.
- `dialog.bb-sheet[data-detents="medium large"]`: a bottom sheet with drag detents. Open it with `showModal()`.
- `<bb-number value="...">`: changing `value` flips the digits.
- `bb.toast(text, { tone, ms, action })`: one toast at a time. `tone` is `success` or `error`.
- `bb.haptic(kind)`: `light`, `medium`, `selection`, `success`, `warning`. Silent outside the launcher. Presses on `.bb-btn`, `.bb-cell[href]`, `.bb-row[href]`, `.bb-fab` and `[data-bb-press]` already fire `light`.
- Springs and durations come from tokens only: `--bb-spring-snappy|smooth|bouncy` and their `-duration` pairs, `--bb-duration-xs|s|m|l`, `--bb-ease`, `--bb-ease-enter`, `--bb-ease-exit`.

Reduced motion is handled by the runtime. Do not add `prefers-reduced-motion` rules of your own.
