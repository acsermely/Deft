// Contact detail drill-down: switches between the list and one contact, and opens the phone's own apps for it.
import { call } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { detailView, paint } from './view.js';

const $ = (id) => document.getElementById(id);
const scroller = document.querySelector('main');
let listAt = 0;

function show(detail) {
  $('listView').hidden = detail;
  $('add').hidden = detail;
  $('detailView').hidden = !detail;
  $('detailBar').hidden = !detail;
}
// The list comes back where it was left.
export function showList() {
  show(false);
  scroller.scrollTop = listAt;
}
const open = (url) => call('android.intents.open', { url }).catch((e) => toast(e.message, { tone: 'error' }));
export function openDetail(c) {
  const fresh = $('detailView').hidden;
  if (fresh) listAt = scroller.scrollTop;
  $('detailTitle').textContent = c.name || 'Unnamed';
  paint('detail', detailView(c, open));
  show(true);
  if (fresh) scroller.scrollTop = 0;
}
