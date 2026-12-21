// Android Back closes the topmost layer (menu, history sheet, dialog) before anything else. The host sends Back to
// history.back() when the WebView can go back, so each open layer pushes one history entry and popstate closes it.
const stack = [];
let skip = 0;

/** A layer opened. close(fromBack) closes it; it must not call leave() when fromBack is true. */
export function enter(close) {
  stack.push(close);
  history.pushState({ layer: stack.length }, '');
}

/** The layer closed some other way (a tap, Esc): drop its history entry. */
export function leave(close) {
  const i = stack.lastIndexOf(close);
  if (i < 0) return;
  stack.splice(i, 1);
  skip += 1;
  history.back();
}

addEventListener('popstate', () => {
  if (skip > 0) { skip -= 1; return; }
  const close = stack.pop();
  if (close) close(true);
});
