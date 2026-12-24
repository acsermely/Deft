---
name: barebone-design
description: Build Barebone apps, pages and any CSS with the launcher design system. Pick a template, compose runtime components (bb-btn, bb-group, bb-tabbar, bb-tile...), use tokens only for gaps. Use for every app, screen or stylesheet in the launcher.
---

# barebone-design

Layout from iOS (large titles, grouped inset lists, floating tab bar, sheets), colour from Nothing (neutrals, one accent, dot numerals). The user picks only an accent and an appearance. You compose; you do not style.

## Minimal read set (stop here and start writing)

1. This file.
2. ONE template from `templates/` (copy it to `index.html`, adapt it).
3. `references/tokens.md` (only if you need a gap token).

Read other references only when the index below says you need them. Do not read all of them.

## Decision tree

1. A template fits? Copy and adapt it. All are lint clean.
   - `list-detail.html`: large-title list, detail card, search, tab bar.
   - `settings.html`: grouped rows, switches.
   - `dashboard-tiles.html`: tiles, Doto number, sparkline.
   - `player.html`: hero, scrubber, transport, volume.
   - `compose-form.html`: top bar with send, fields, segmented control.
   - `chat.html`: top bar, scrolling middle, text box fixed above the keyboard.
   - `onboarding.html`: cover, one primary action.
2. None fits? Closest template plus components (`references/components.md`), not new CSS.
3. Still a gap? A semantic token in `@layer bb.components { }` in `app.css`. Layout glue only.
4. A home widget card with live data? `references/recipes/widgets.md`.
5. Should it also work in a browser, wide screens, or sharing the app? `references/recipes/web.md`.
6. A hosted website, or an app that loads CDN libraries? Offline mode is handled by the app's own service worker: `references/recipes/offline.md`.

Page skeleton: link order `base.css`, `tokens.css`, `components.css`, `theme.css`, then `./app.css` (FL603). Wrap in `<div class="bb-app">`, scroll in `<main class="bb-scroll">`; bars go beside it, never inside it, so they stay on screen with the keyboard open (`references/structure.md` section 3). `main.js` starts with a `//` comment, then `import '/_barebone/v1/motion.js';`. Add `modulepreload` links for the modules `main.js` loads (`references/structure.md` section 2) so they fetch in parallel.

## Accent map

The accent marks the primary action and one active indicator per screen. Nothing else.

| Component | Colour |
|---|---|
| `.bb-btn[data-primary]` (one per screen) | `--bb-accent` fill, `--bb-on-accent` text |
| secondary `.bb-btn`, `.bb-btn-soft` | `--bb-fill` fill, `--bb-label` text |
| `.bb-switch`, `.bb-segmented`, `.bb-chip`, links, focus | `--bb-label` / `--bb-fill`, no accent |
| `.bb-tabbar` selected | `--bb-label` plus one 4px `--bb-accent` dot |
| `.bb-slider`, `.bb-progress` | `--bb-label`; accent only with `data-live` |
| badges, unread dots | `--bb-accent` |
| errors | `--bb-error` with icon and text (`.bb-alert`, `.bb-toast`) |

Text `--bb-label`, `-2`, `-3`, `-4`; surfaces `--bb-bg`, `--bb-bg-grouped`, `--bb-bg-elevated`; fills `--bb-fill`..`--bb-fill-4`; `--bb-separator`; status `--bb-success|warning|error`.

## Hard rules (lint enforces most)

- No hex, `rgb()`, `oklch()` (FL610). `color-mix()` of tokens is fine.
- No `cubic-bezier()`, `steps()`, `@keyframes` (FL627/628); raw `200ms` warns (FL631). Use `--bb-duration-*`, `--bb-ease*`, `--bb-spring-*`.
- Every CSS rule inside `@layer bb.components { }` or `@layer bb.utilities { }` (FL629).
- No inline `style=""`, `<style>`, inline `<script>`, `on*` attributes (FL102/103/106).
- Accent token only in `.bb-btn[data-primary]`, `.bb-fab[data-primary]`, `.bb-tabbar`, `.bb-badge`, `[data-live]` (FL616).
- One `data-primary` per visible screen; each `<dialog>` and each `hidden` container counts separately (FL630).
- Persistence: `store()` from `/_barebone/v1/store.js`, never raw `localStorage` (FL403). Phone features: `call()` from `/_barebone/v1/bridge.js` (read `js-bridge` index).
- Use `el.hidden`, not your own display rule. Destructive actions: `await bb.confirm(...)`.
- Icons: `<bb-icon name="..." aria-hidden="true">`, names only from `references/icons.md`; never glyphs (FL618). Never set a font-family (FL611).
- Tap targets 48px. Every control has text or `aria-label`. Heading levels never skip (FL625).
- Wiring: every button and `data-action` needs a handler in JS (lint warns FL633).

## Self-check (before saying done)

1. `app_write`/`app_edit` print the lint errors of that file; `app_verify` lints the whole app, lists its warnings and loads it. Zero errors. External: `bun tools/barebone-lint/cli.js <appDir>`.
2. `app_verify` also clicks up to 12 visible controls (buttons, tabs, `data-action`, `#hash` links, checkboxes, ranges) in a hidden page with the bridge stubbed (bridge calls are recorded, not run; destructive ones are skipped). Read its lines:
   - `ERROR ... [uncaught]`: a handler or load code threw; fix first.
   - `WARN smoke <el> — click changed nothing`: no DOM change, hash change, dialog, focus move, checkbox toggle or bridge call within 150 ms; the handler is missing, bound to another selector/id, or waits on state. Fix it.
   - `INFO smoke <el> — disabled at load`: not clicked. Fine if it enables after input; a Start button that never enables is a bug.
   Still read the JS: each `id`, `data-action` and class must be bound. Green does not mean every flow works.
3. One primary, heading order, classes exist in `references/components.md`, no fixed widths that overflow.
4. Claude Code only: emulator screenshot in light and dark. Never `connectedAndroidTest`.

## Reference index (read only when the need matches)

- `references/structure.md`: page structure rules (tab bar vs none, FAB placement, sheets, persistence detail), type classes, icons, motion behaviours.
- `references/components.md`: layout, type, buttons, switches, sliders. `references/components/screens.md`: lists/cells, cards, bars, tab bar, sheets, alerts, inputs, hook properties.
- `references/recipes.md`: index of `recipes/bridge.md` (manifest, bridge, wallpaper), `recipes/persistence.md` (store, state modules, splitting `main.js`), `recipes/layout.md` (patterns), `recipes/widgets.md` (home widget card with live data, `net.fetch`, `widgets.update`, states), `recipes/web.md` (the app outside Barebone: browser fallbacks, wide screens, sharing), `recipes/offline.md` (opening without internet: the service worker).
- `references/runtime-api.md`: `html`, `render`, `repeat`, `dialog`, `confirm`, `prompt`, `toast`, `routes`.
- `references/motion.md`: morphs, sheets, toasts. `references/lint.md`: every FL rule (FL634 to FL636 for packages with a widget page).
- `references/tokens.md`, `references/icons.md`: generated; never edit.
- Device: `docs_read path=barebone-design/references/<file>`. Claude Code: `.claude/skills/barebone-design/references/<file>`.
