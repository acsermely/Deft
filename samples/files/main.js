// Files: browse the picked folder (or Downloads) through the files bridge; actions on one file or folder.
import '/_barebone/v1/motion.js';
import { ready, call, inLauncher } from '/_barebone/v1/bridge.js';
import { back, toast } from '/_barebone/v1/app.js';
import { paintList } from './view.js';
import { openSheet, wireSheet, askName } from './sheet.js';
import { sorted, join } from './names.js';

const $ = (id) => document.getElementById(id);
const state = { bridge: inLauncher(), rows: [], note: '', top: true, loading: true };
// The folders from the top to the open one. Paths come from the phone and are never taken apart here.
let trail = [{ name: 'Files', path: '' }];
let asked = 0;
let shown = false;

const here = () => trail[trail.length - 1];
const act = { open: (r) => show([...trail, r]), more: openSheet, pick };

function paint() {
  $('title').textContent = here().name;
  $('up').hidden = trail.length < 2;
  $('crumb').textContent = trail.length > 2 ? trail.slice(1, -1).map((f) => f.name).join(' / ') : '';
  $('mkdir').hidden = !state.bridge || state.top || !!state.note;
  if (paintList(state, act) && !shown) { shown = true; bb.enter($('list')); }
}

async function show(next) {
  // Only the newest request paints: a slow folder the user has left is dropped.
  const mine = ++asked;
  try {
    const rows = await call('files.listDir', { path: next[next.length - 1].path });
    if (mine !== asked) return;
    const list = sorted(Array.isArray(rows) ? rows : []);
    // Without a picked folder the top lists the phone's shared folders, by full path.
    Object.assign(state, { rows: list, note: '', top: next.length === 1 && list.some((r) => r.path.startsWith('/')) });
  } catch (e) {
    if (mine !== asked) return;
    Object.assign(state, { rows: [], note: e.message || 'Pick a folder to browse.', top: false });
  }
  state.loading = false;
  trail = next;
  paint();
}
const reload = () => show(trail);
const up = () => show(trail.slice(0, -1));

async function pick() {
  try {
    await call('files.pickTree', {});
    await show(trail.slice(0, 1));
  } catch (e) { if (e.code !== 'cancelled') toast(e.message, { tone: 'error' }); }
}
async function newFolder() {
  const name = await askName('New folder', '', state.rows);
  if (!name) return;
  try {
    await call('files.mkdir', { path: join(here().path, name) });
    await reload();
  } catch (e) { toast(e.message, { tone: 'error' }); }
}

wireSheet({ rows: () => state.rows, dir: () => here().path, reload });
$('folder').addEventListener('click', pick);
$('up').addEventListener('click', up);
$('mkdir').addEventListener('click', newFolder);
back(() => {
  if (trail.length < 2 || document.querySelector('dialog[open]')) return false;
  up();
  return true;
});
document.addEventListener('visibilitychange', () => { if (!document.hidden && state.bridge && !state.loading) reload(); });
paint();
if (state.bridge) ready().then(reload, reload);
else { state.loading = false; paint(); }
// Opens without the internet too: see sw.js.
if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => undefined);
