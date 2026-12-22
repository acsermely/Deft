// The page stays blank until the open chat, the icons and the text font are there, so it does not build up piece by
// piece. A slow or missing icon or font holds it back for a moment only.
const drawn = Promise.race([
  Promise.all([fetch('/_barebone/v1/icons.svg').then((r) => r.text()), document.fonts.load('1rem Geist')]).catch(() => undefined),
  new Promise((done) => setTimeout(done, 600)),
]);

export async function reveal(paint) {
  await drawn;
  paint();
  requestAnimationFrame(() => { document.querySelector('.ag-app').dataset.ready = ''; });
}
