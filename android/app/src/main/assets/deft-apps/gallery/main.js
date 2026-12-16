// Photo grid: pick photos with the system photo picker (files.pickMedia). Status goes to #log and the console.
// "Open with → Gallery" from another app shows the picture at the top of the grid.
import '/_deft/v1/motion.js';
import { call, on } from '/_deft/v1/bridge.js';
const $ = (id) => document.getElementById(id);

function status(text) {
  $('log').textContent = text;
  console.log('GAL ' + text);
}

// files.pickMedia returns a same-origin url the page can load (the content:// uri stays on the host).
async function pickPhoto() {
  status('picking');
  const { url, mime } = await call('files.pickMedia', { mime: 'image/*' });
  const cell = document.createElement('figure');
  const img = document.createElement('img');
  img.alt = 'Picked photo';
  img.src = url;
  const caption = document.createElement('figcaption');
  caption.className = 'deft-caption deft-truncate';
  caption.textContent = mime;
  cell.append(img, caption);
  $('grid').prepend(cell);
  status('picked ' + mime);
}

$('load').addEventListener('click', () => {
  pickPhoto().catch((e) => status(e && e.code === 'cancelled' ? 'cancelled' : 'FAIL ' + ((e && (e.name + ': ' + e.message)) || String(e))));
});
// A picture another app opened with Gallery. The file was copied into the share inbox;
// read it once by id.
async function showOpened(event) {
  for (const item of event.items || []) {
    const { mime, data } = await call('share.read', { id: item.id });
    const cell = document.createElement('figure');
    const img = document.createElement('img');
    img.alt = item.name;
    img.src = URL.createObjectURL(new Blob([data], { type: mime }));
    const caption = document.createElement('figcaption');
    caption.className = 'deft-caption deft-truncate';
    caption.textContent = 'Opened: ' + item.name;
    cell.append(img, caption);
    $('grid').prepend(cell);
    status(`opened ${item.name} (${event.type}, ${item.size} bytes)`);
  }
}

on('share.viewReceived', (event) => {
  showOpened(event).catch((e) => status('FAIL ' + ((e && (e.name + ': ' + e.message)) || String(e))));
});
status('ready');
