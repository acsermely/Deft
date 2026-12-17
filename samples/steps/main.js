// Steps: one main.js for the app page (#big) and the 1x1 home widget (#value); lint FL602 wants it in every page.
// Widget refresh: when the widget page is shown (load + visibilitychange). A timed background run would need the
// `background` capability and costs a hidden page per run, so it is left out on purpose.
// DEVICE-UNCHECKED (steps widget): confirm the widget refreshes on returning Home and the OS prompt appears in the app only.
import '/_barebone/v1/motion.js';
import { ready, call } from '/_barebone/v1/bridge.js';
import { store } from '/_barebone/v1/store.js';

const GOAL = 10000;
const $ = (id) => document.getElementById(id);
const cache = store('steps', { today: null });
const widget = !!$('value');

// Widget tile fits 4 glyphs: 9999 and below as is, above that "12k" (thousands, rounded down).
const compact = (n) => (n > 9999 ? `${Math.floor(n / 1000)}k` : String(n));

function paint(n, note) {
  const text = n === null || n === undefined ? '--' : String(n);
  if (widget) {
    const t = n === null || n === undefined ? text : compact(n);
    $('value').textContent = t;
    $('value').style.setProperty('--bb-glyphs', String(Math.max(3, t.length)));
  } else {
    $('big').textContent = text;
    const bar = $('bar');
    bar.style.setProperty('--bb-value', Math.min(100, ((n || 0) / GOAL) * 100) + '%');
    bar.setAttribute('aria-valuenow', String(n || 0));
    $('note').textContent = note;
  }
}

async function refresh() {
  paint(cache.value.today, 'Last known count');
  try {
    await ready();
    const r = await call('sensors.stepsToday');
    cache.value = { today: r.today };
    paint(r.today, r.today >= GOAL ? 'Goal reached' : `${(GOAL - r.today).toLocaleString()} to your ${GOAL.toLocaleString()} goal`);
  } catch (e) {
    // A widget cannot show the OS prompt; the app page asks, and the widget shows the cached value or "--".
    paint(cache.value.today, e.code === 'os_permission_missing' ? 'Allow activity access to count steps' : 'Steps are not available');
  }
}

refresh();
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
if (widget) document.body.addEventListener('click', () => { Promise.resolve(self.bb?.open?.()).catch(() => {}); });
