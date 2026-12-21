// Calendar data: reads the phone's events for a span, and turns each into local times with the days it covers.
import { call } from '/_barebone/v1/bridge.js';

const PAGE = 100;
const DAY = 86400000;

export const startOfDay = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate());
export const addDays = (d, n) => new Date(d.getFullYear(), d.getMonth(), d.getDate() + n);

// The phone stores an all-day event as UTC midnights. These turn them into the same dates here, and back.
const fromUtcDate = (ms) => { const d = new Date(ms); return new Date(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()).getTime(); };
export const toUtcDate = (ms) => { const d = new Date(ms); return Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()); };

export function normalise(e) {
  const allDay = e.allDay ?? (e.dtEnd > e.dtStart && e.dtStart % DAY === 0 && e.dtEnd % DAY === 0);
  return { ...e, allDay, start: allDay ? fromUtcDate(e.dtStart) : e.dtStart, end: allDay ? fromUtcDate(e.dtEnd) : e.dtEnd };
}

// One answer holds at most 100 events, so a full one is asked again in halves.
async function read(start, end) {
  const rows = await call('calendar.listEvents', { start, end, limit: PAGE });
  if (!Array.isArray(rows)) return [];
  if (rows.length < PAGE || end - start <= 3600000) return rows;
  const middle = Math.floor((start + end) / 2);
  return [...await read(start, middle), ...await read(middle, end)];
}

/** The events that touch start..end (ms), each once. A day more on both sides, because all-day events are in UTC. */
export async function readEvents(start, end) {
  const seen = new Map();
  for (const e of await read(start - DAY, end + DAY)) seen.set(`${e.eventId} ${e.dtStart}`, e);
  return [...seen.values()].map(normalise);
}

/** The events on the day `d`, all-day ones first. One that ends at midnight is not on the next day. */
export function onDay(events, d) {
  const from = startOfDay(d).getTime();
  const to = addDays(d, 1).getTime();
  return events.filter((e) => e.start < to && (e.end > from || e.start >= from))
    .sort((a, b) => b.allDay - a.allDay || a.start - b.start || a.title.localeCompare(b.title));
}
