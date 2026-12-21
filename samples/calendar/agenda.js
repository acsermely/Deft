// Day agenda: the selected day's events as tappable cells, and the empty states.
import { startOfDay, addDays } from './events.js';

function el(tag, cls, text) {
  const node = document.createElement(tag);
  node.className = cls;
  if (text !== undefined && text !== null) node.textContent = text;
  return node;
}

function icon(name, cls) {
  const node = document.createElement('bb-icon');
  node.setAttribute('name', name);
  node.setAttribute('aria-hidden', 'true');
  if (cls) node.className = cls;
  return node;
}

export function emptyState(iconName, title, text) {
  const box = el('div', 'bb-empty');
  box.append(icon(iconName), el('h2', 'bb-title3', title), el('p', 'bb-subhead', text));
  return box;
}

const clock = (ms) => new Date(ms).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });

// What the event's time is on this day: an event over several days only starts on its first and ends on its last.
export function timeOn(e, day) {
  const from = startOfDay(day).getTime();
  const to = addDays(day, 1).getTime();
  if (e.allDay || (e.start < from && e.end >= to)) return 'All day';
  if (e.start < from) return `Until ${clock(e.end)}`;
  if (e.end > to) return `From ${clock(e.start)}`;
  return e.end > e.start ? `${clock(e.start)} – ${clock(e.end)}` : clock(e.start);
}

// Fills box with a group of rows, one per event. Returns the group, or null when empty.
export function renderAgenda(box, day, rows, onOpen) {
  if (!rows.length) {
    box.replaceChildren(emptyState('calendar', 'No events', 'Tap + to add one.'));
    return null;
  }
  const group = el('div', 'bb-group');
  rows.forEach((e) => {
    const b = el('button', 'bb-cell');
    b.type = 'button';
    b.setAttribute('data-bb-press', '');
    const body = el('span', 'bb-cell-body');
    body.append(el('span', 'bb-body bb-cell-title', e.title || '(No title)'), el('span', 'bb-footnote bb-cell-sub', timeOn(e, day)));
    b.append(body);
    if (e.recurring) b.append(icon('refresh-cw'));
    b.append(icon('chevron-right', 'bb-chevron'));
    b.addEventListener('click', () => onOpen(e));
    group.append(b);
  });
  box.replaceChildren(group);
  return group;
}
