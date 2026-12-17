// Steps: today's step count from the phone's step counter, against a daily goal. Refreshes on open and whenever the
// page becomes visible again; the last count is kept so the screen is never blank.
import '/_barebone/v1/motion.js';
import { ready, call } from '/_barebone/v1/bridge.js';
import { store } from '/_barebone/v1/store.js';

const GOAL = 10000;
const $ = (id) => document.getElementById(id);
const cache = store('steps', { today: null });

function paint(n, note) {
  $('big').textContent = n === null || n === undefined ? '--' : String(n);
  const bar = $('bar');
  bar.style.setProperty('--bb-value', Math.min(100, ((n || 0) / GOAL) * 100) + '%');
  bar.setAttribute('aria-valuenow', String(n || 0));
  $('note').textContent = note;
}

async function refresh() {
  paint(cache.value.today, 'Last known count');
  try {
    await ready();
    const r = await call('sensors.stepsToday');
    cache.value = { today: r.today };
    paint(r.today, r.today >= GOAL ? 'Goal reached' : `${(GOAL - r.today).toLocaleString()} to your ${GOAL.toLocaleString()} goal`);
  } catch (e) {
    paint(cache.value.today, e.code === 'os_permission_missing' ? 'Allow activity access to count steps' : 'Steps are not available');
  }
}

refresh();
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
