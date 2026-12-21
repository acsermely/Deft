// Month grid: a weekday row and one button per day, with a dot on days that have events. main.js passes the state in.
import { onDay } from './events.js';

const sameDay = (a, b) => a.toDateString() === b.toDateString();

// The first day of the week where the user lives, 0 for Sunday. Monday when the browser does not say.
function firstWeekday() {
  try {
    const locale = new Intl.Locale(navigator.language);
    return (locale.getWeekInfo?.() ?? locale.weekInfo).firstDay % 7;
  } catch (e) {
    return 1;
  }
}

export function renderGrid(grid, view, selected, events, onPick) {
  const first = firstWeekday();
  const cells = [];
  for (let i = 0; i < 7; i++) {
    const el = document.createElement('div');
    el.className = 'bb-caption bb-cal-dow';
    // 3 January 2021 was a Sunday.
    el.textContent = new Date(2021, 0, 3 + first + i).toLocaleDateString(undefined, { weekday: 'narrow' });
    cells.push(el);
  }
  const blanks = (new Date(view.getFullYear(), view.getMonth(), 1).getDay() - first + 7) % 7;
  for (let i = 0; i < blanks; i++) {
    const spacer = document.createElement('div');
    spacer.className = 'bb-cal-spacer';
    cells.push(spacer);
  }
  const days = new Date(view.getFullYear(), view.getMonth() + 1, 0).getDate();
  const today = new Date();
  for (let day = 1; day <= days; day++) {
    const d = new Date(view.getFullYear(), view.getMonth(), day);
    const count = onDay(events, d).length;
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'bb-cal-day bb-body';
    b.textContent = String(day);
    const name = d.toLocaleDateString(undefined, { weekday: 'long', month: 'long', day: 'numeric' });
    b.setAttribute('aria-label', count ? `${name}, ${count} ${count === 1 ? 'event' : 'events'}` : name);
    b.setAttribute('aria-pressed', String(sameDay(d, selected)));
    b.classList.toggle('today', sameDay(d, today));
    b.classList.toggle('on', sameDay(d, selected));
    b.classList.toggle('busy', count > 0);
    b.addEventListener('click', () => onPick(d));
    cells.push(b);
  }
  grid.replaceChildren(...cells);
}
