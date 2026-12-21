// Calendar: month grid, day agenda and the event sheet, on the phone's own calendars.
import '/_barebone/v1/motion.js';
import { ready, call, inLauncher } from '/_barebone/v1/bridge.js';
import { renderGrid } from './grid.js';
import { renderAgenda, emptyState } from './agenda.js';
import { readEvents, onDay, startOfDay } from './events.js';
import { openSheet, initSheet } from './sheet.js';

const $ = (id) => document.getElementById(id);
const monthOf = (d) => new Date(d.getFullYear(), d.getMonth(), 1);
let selected = startOfDay(new Date());
let view = monthOf(selected);
let events = [];
let calendars = [];
let failure = '';
let loading = 0;

function paint() {
  $('monthTitle').textContent = view.toLocaleString(undefined, { month: 'long', year: 'numeric' });
  $('today').hidden = selected.getTime() === startOfDay(new Date()).getTime();
  renderGrid($('grid'), view, selected, events, (d) => { selected = d; paint(); });
  $('dayLabel').textContent = selected.toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long' });
  if (!inLauncher()) $('agenda').replaceChildren(emptyState('smartphone', 'Open in Barebone', 'Calendar needs the launcher bridge.'));
  else if (failure) $('agenda').replaceChildren(emptyState('circle-alert', "Can't load calendar", failure));
  else return renderAgenda($('agenda'), selected, onDay(events, selected), openSheet);
  return null;
}

async function load() {
  if (!inLauncher()) { paint(); return; }
  // Only the newest load paints: a slow answer for a month the user has left is dropped.
  const mine = ++loading;
  try {
    await ready();
    const list = await call('calendar.listCalendars', {});
    const found = await readEvents(view.getTime(), new Date(view.getFullYear(), view.getMonth() + 1, 1).getTime());
    if (mine !== loading) return;
    calendars = Array.isArray(list) ? list : [];
    events = found;
    failure = '';
  } catch (e) {
    if (mine !== loading) return;
    events = [];
    failure = e.message || 'Allow Calendar for this app, and Calendar access for Barebone.';
  }
  const group = paint();
  if (group) bb.enter(group);
}

// Shows the month of `day` and picks it.
function go(day) {
  selected = startOfDay(day);
  view = monthOf(selected);
  events = [];
  paint();
  return load();
}
function turn(months) {
  const month = new Date(view.getFullYear(), view.getMonth() + months, 1);
  const now = new Date();
  go(monthOf(now).getTime() === month.getTime() ? now : month);
}

initSheet({ calendars: () => calendars, saved: (start) => go(new Date(start)), reload: load });
$('prev').addEventListener('click', () => turn(-1));
$('next').addEventListener('click', () => turn(1));
$('today').addEventListener('click', () => go(new Date()));
$('add').addEventListener('click', () => openSheet(null, selected));
// Another app may have changed the calendar, or midnight may have passed.
document.addEventListener('visibilitychange', () => { if (!document.hidden) load(); });
paint();
load();
// Opens without the internet too: see sw.js.
if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => undefined);
