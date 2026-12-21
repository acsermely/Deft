// Contacts: list with search, a detail drill-down, and the new or edit sheet.
import '/_barebone/v1/motion.js';
import { ready, call, on, inLauncher } from '/_barebone/v1/bridge.js';
import { back, toast } from '/_barebone/v1/app.js';
import { listView, paint } from './view.js';
import { matches } from './names.js';
import { openForm, wireForm } from './form.js';
import { showList, openDetail } from './detail.js';
import { readShare } from './shared.js';

const $ = (id) => document.getElementById(id);
let people = [];
let openId = null;
let note = '';
let loaded = !inLauncher();
let shown = false;
let asked = 0;

function paintList() {
  if (!loaded) return;
  const query = $('q').value.trim();
  const rows = query ? people.filter((c) => matches(c, query)) : people;
  paint('list', listView({ bridge: inLauncher(), note, query, rows }, openContact));
  if (rows.length && !shown) { shown = true; bb.enter($('list')); }
}
function closeContact() {
  openId = null;
  showList();
}
function openContact(id) {
  const c = people.find((x) => x.id === id);
  // Deleted here or in another app: back to the list.
  if (!c) { closeContact(); return; }
  openId = id;
  openDetail(c);
}
async function load() {
  // Only the newest load paints.
  const mine = ++asked;
  try {
    await ready();
    const list = await call('contacts.list', { limit: 10000 });
    if (mine !== asked) return;
    people = Array.isArray(list) ? list : [];
    note = '';
  } catch (e) {
    if (mine !== asked) return;
    people = [];
    note = e.message || 'Allow Contacts for this app, and Contacts access for Barebone.';
  }
  loaded = true;
  paintList();
  if (openId) openContact(openId);
}

wireForm(load);
$('q').addEventListener('input', paintList);
$('add').onclick = () => openForm(null);
$('back').onclick = closeContact;
$('edit').onclick = () => openForm(people.find((c) => c.id === openId));
back(() => {
  if (!openId || document.querySelector('dialog[open]')) return false;
  closeContact();
  return true;
});
if (inLauncher()) {
  on('contacts.changed', load);
  on('share.received', async (share) => {
    try {
      const found = await readShare(share);
      if (found) openForm(null, found);
      else toast('Nothing in this share to save as a contact');
    } catch (e) { toast(e.message, { tone: 'error' }); }
  });
  document.addEventListener('visibilitychange', () => { if (!document.hidden) load(); });
  load();
} else paintList();
// Opens without the internet too: see sw.js.
if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => undefined);
