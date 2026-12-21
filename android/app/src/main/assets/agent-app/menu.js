// One shared popover menu. The caller gives the anchor and a function that builds the content; the menu opens above or
// below the anchor, and repaints with `refresh()` while open so a state change shows without closing it.
import { render } from '/_barebone/v1/dom.js';
import { enter, leave } from './nav.js';

const menu = document.getElementById('menu');
let build = null;
let anchorEl = null;
let place = { up: true, end: false };

function position() {
  if (!anchorEl) return;
  const a = typeof anchorEl === 'function' ? anchorEl() : anchorEl;
  if (!a) return;
  const r = a.getBoundingClientRect();
  const w = menu.offsetWidth;
  const h = menu.offsetHeight;
  const x = place.end ? r.right - w : r.left;
  const left = Math.max(8, Math.min(x, innerWidth - w - 8));
  const top = place.up && r.top - h - 6 >= 8 ? r.top - h - 6 : Math.min(r.bottom + 6, innerHeight - h - 8);
  menu.style.setProperty('--ag-x', `${Math.round(left)}px`);
  menu.style.setProperty('--ag-y', `${Math.round(Math.max(8, top))}px`);
}

/** Opens the menu at `anchor` (an element, or a function that finds it again after a repaint). fn() returns the template for the content. opts: { up, end }. */
export function openMenu(anchor, fn, opts = {}) {
  build = fn;
  anchorEl = anchor;
  place = { up: opts.up !== false, end: !!opts.end };
  render(menu, fn());
  if (!menu.matches(':popover-open')) { menu.showPopover(); enter(onBack); }
  position();
}

export function closeMenu() {
  if (menu.matches(':popover-open')) menu.hidePopover();
}

/** Repaints an open menu. */
export function refreshMenu() {
  if (!build || !menu.matches(':popover-open')) return;
  render(menu, build());
  position();
}

function onBack(fromBack) {
  if (!fromBack) return;
  menu.hidePopover();
}

menu.addEventListener('toggle', (e) => {
  if (e.newState === 'closed') { build = null; anchorEl = null; leave(onBack); }
});
