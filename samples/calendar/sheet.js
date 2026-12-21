// Event sheet: a dialog that creates, edits and deletes one event. Saves go through the bridge.
import { call } from '/_barebone/v1/bridge.js';
import { confirm, toast } from '/_barebone/v1/app.js';
import { startOfDay, addDays, toUtcDate } from './events.js';

const $ = (id) => document.getElementById(id);
const sheet = $('sheet');
const HOUR = 3600000;
let event = null;
let before = {};
let length = HOUR;
let deps = null;

const pad = (n) => String(n).padStart(2, '0');
const dateText = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const toInput = (ms, allDay) => { const d = new Date(ms); return allDay ? dateText(d) : `${dateText(d)}T${pad(d.getHours())}:${pad(d.getMinutes())}`; };
// A bare date is read as UTC by Date, so the local midnight is spelled out.
const fromInput = (value) => new Date(value.includes('T') ? value : `${value}T00:00`).getTime();
const writable = (c) => c.writable !== false;

// The last day of an all-day event is shown, and the phone stores the day after it.
function setTimes(start, end, allDay) {
  for (const id of ['fStart', 'fEnd']) $(id).type = allDay ? 'date' : 'datetime-local';
  $('fStart').value = toInput(start, allDay);
  $('fEnd').value = toInput(allDay ? addDays(new Date(end), -1).getTime() : end, allDay);
  length = Math.max(0, fromInput($('fEnd').value) - fromInput($('fStart').value));
}
function fields() {
  const allDay = $('fAllDay').checked;
  const start = fromInput($('fStart').value);
  const last = fromInput($('fEnd').value);
  const times = allDay ? { dtStart: toUtcDate(start), dtEnd: toUtcDate(addDays(new Date(last), 1).getTime()) } : { dtStart: start, dtEnd: last };
  return { title: $('fTitle').value.trim(), description: $('fDesc').value.trim(), allDay, ...times };
}

function defaultStart(day) {
  const now = new Date();
  if (startOfDay(now).getTime() !== day.getTime()) return day.getTime() + 9 * HOUR;
  return new Date(now.getFullYear(), now.getMonth(), now.getDate(), now.getHours() + 1).getTime();
}

// Opens the sheet for the event `e`, or for a new one on `day`.
export function openSheet(e, day) {
  event = e;
  const cals = deps.calendars();
  const own = cals.filter(writable);
  const locked = e ? !cals.some((c) => c.id === e.calendarId && writable(c)) : false;
  if (!e && !own.length) { toast('No calendar on this phone takes new events', { tone: 'error' }); return; }
  $('formTitle').textContent = !e ? 'New event' : locked ? 'Event' : 'Edit event';
  $('fTitle').value = e ? e.title : '';
  $('fDesc').value = e ? e.description || '' : '';
  $('fAllDay').checked = !!e?.allDay;
  const start = e ? e.start : defaultStart(day);
  setTimes(start, e ? e.end : start + HOUR, !!e?.allDay);
  $('fCalendar').replaceChildren(...own.map((c) => new Option(c.name, c.id)));
  $('calendarRow').hidden = !!e || own.length < 2;
  for (const id of ['fTitle', 'fDesc']) $(id).disabled = locked;
  for (const id of ['fStart', 'fEnd', 'fAllDay']) $(id).disabled = locked || !!e?.recurring;
  $('note').textContent = locked ? 'This calendar is read-only.' : e?.recurring ? 'This event repeats. Changes apply to every repeat, and its times can only be changed in your calendar app.' : '';
  $('note').hidden = !$('note').textContent;
  $('saveRow').hidden = locked;
  $('deleteRow').hidden = !e || locked;
  before = fields();
  if (!sheet.open) sheet.showModal();
}

async function save() {
  const now = fields();
  if (!(now.dtEnd >= now.dtStart)) { toast('The event ends before it starts', { tone: 'error' }); return; }
  if (event) {
    const changed = Object.fromEntries(Object.entries(now).filter(([k, v]) => v !== before[k]));
    // The three belong together: the phone reads an all-day event's times in UTC.
    if ('dtStart' in changed || 'dtEnd' in changed || 'allDay' in changed) Object.assign(changed, { dtStart: now.dtStart, dtEnd: now.dtEnd });
    if (Object.keys(changed).length) await call('calendar.update', { eventId: event.eventId, ...changed });
  } else {
    const { allDay, ...rest } = now;
    await call('calendar.create', { calendarId: $('fCalendar').value, ...rest, ...(allDay ? { allDay } : {}) });
  }
  sheet.close();
  await deps.saved(fromInput($('fStart').value));
}
async function remove() {
  const ask = event.recurring ? 'Delete this event and all its repeats?' : 'Delete this event?';
  if (!(await confirm(ask, { destructive: true, ok: 'Delete' }))) return;
  await call('calendar.delete', { eventId: event.eventId });
  sheet.close();
  await deps.reload();
}

// The sheet covers the page, so a failure is shown as a toast, and the button works again after it.
async function run(button, work) {
  if (button.disabled) return;
  button.disabled = true;
  try { await work(); } catch (e) { toast(e.message, { tone: 'error' }); } finally { button.disabled = false; }
}

// d: { calendars() -> list, saved(start ms), reload() }
export function initSheet(d) {
  deps = d;
  $('form').addEventListener('submit', (ev) => { ev.preventDefault(); run($('save'), save); });
  $('del').addEventListener('click', () => run($('del'), remove));
  $('fAllDay').addEventListener('change', () => {
    const allDay = $('fAllDay').checked;
    const start = fromInput($('fStart').value);
    const last = fromInput($('fEnd').value);
    if (allDay) setTimes(start, addDays(new Date(last), 1).getTime(), true);
    else setTimes(start + 9 * HOUR, last + 10 * HOUR, false);
  });
  // Moving the start moves the end with it.
  $('fStart').addEventListener('change', () => {
    if ($('fStart').value) $('fEnd').value = toInput(fromInput($('fStart').value) + length, $('fAllDay').checked);
  });
  $('fEnd').addEventListener('change', () => { if ($('fEnd').value) length = Math.max(0, fromInput($('fEnd').value) - fromInput($('fStart').value)); });
}
