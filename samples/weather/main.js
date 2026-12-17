// Weather: one main.js for the app page (#big) and the 1x1 home widget (#value); lint FL602 wants it in every page.
// The widget frame has no geolocation and its storage is not the app's: the app pushes with widgets.update (title "<temp>|<code>|<lat>|<lon>", position rounded to 2 decimals; the launcher hides that card
// while the app has a placed widget) and the widget reads it with widgets.list. The widget shows the pushed values
// at once, then fetches Open-Meteo itself for the pushed position when its cache is older than 15 minutes, on load
// and whenever it becomes visible. The position only changes when the Weather app is opened; with none pushed
// the tile shows a dash. No IP lookup, no background run (too heavy for one number).
// DEVICE-UNCHECKED (weather widget): open the app once, go Home: the tile shows the temperature, and updates on unlock after 15 min (a dash before).
import '/_barebone/v1/motion.js';
import { ready, call } from '/_barebone/v1/bridge.js';
import { store } from '/_barebone/v1/store.js';
const MAX_AGE_MS = 15 * 60 * 1000;
const NONE = '—'; const $ = (id) => document.getElementById(id);
const widget = !!$('value');
const cache = store('weather', { at: 0, pos: null, temp: null, code: null, hi: null, lo: null });
const WORDS = [[0, 'Clear'], [2, 'Partly cloudy'], [3, 'Overcast'], [48, 'Fog'], [57, 'Drizzle'], [67, 'Rain'], [77, 'Snow'], [82, 'Rain showers'], [86, 'Snow showers'], [99, 'Thunderstorm']];
const word = (c) => (WORDS.find(([max]) => c <= max) || [0, NONE])[1];
const deg = (t) => (typeof t === 'number' ? `${Math.round(t)}°` : NONE);
const CARD = 'now';
function paint(note) {
  const d = cache.value;
  if (widget) {
    const text = deg(d.temp);
    $('value').textContent = text;
    $('value').style.setProperty('--bb-glyphs', String(Math.max(3, text.length)));   // "-12°" is 4 glyphs
    return;
  }
  $('big').textContent = deg(d.temp);
  $('cond').textContent = d.code === null ? NONE : word(d.code);
  $('range').textContent = typeof d.hi === 'number' ? `High ${deg(d.hi)}  Low ${deg(d.lo)}` : '';
  if (note) $('note').textContent = note;
}
function position() {
  if (cache.value.pos && (widget || Date.now() - cache.value.at < MAX_AGE_MS)) return Promise.resolve(cache.value.pos);
  if (widget) return Promise.reject(new Error('no position pushed'));
  return new Promise((resolve, reject) => {
    if (!navigator.geolocation) return reject(new Error('no geolocation'));
    navigator.geolocation.getCurrentPosition(
      (p) => resolve({ lat: Math.round(p.coords.latitude * 100) / 100, lon: Math.round(p.coords.longitude * 100) / 100 }),
      reject, { maximumAge: 600000, timeout: 15000 });
  });
}
// App page: publish the reading for the widget. A failure (grant not given yet) only leaves the tile on its last value.
async function push(d) {
  try { await call('widgets.update', { id: CARD, title: `${d.temp}|${d.code}|${d.pos.lat}|${d.pos.lon}` }); } catch { /* the widget keeps its last value */ }
}
// Widget page: adopt the app's pushed position (and its reading) when it is new; a dash until one was pushed.
async function pull() {
  try {
    await ready();
    const card = (await call('widgets.list')).find((c) => c.id === CARD);
    const [temp, code, lat, lon] = (card?.title || '').split('|').map(Number);
    const p = cache.value.pos;
    if (Number.isFinite(lat) && Number.isFinite(lon) && (!p || p.lat !== lat || p.lon !== lon)) {
      cache.value = { at: 0, pos: { lat, lon }, temp: Number.isFinite(temp) ? temp : null, code: Number.isFinite(code) ? code : null, hi: null, lo: null };
    }
  } catch { /* no grant yet: keep the last value */ }
  paint();
}
async function refresh() {
  paint();
  if (widget) await pull();
  if (Date.now() - cache.value.at < MAX_AGE_MS && cache.value.temp !== null) return push(cache.value);
  try {
    const pos = await position();
    await ready();
    const q = `latitude=${pos.lat}&longitude=${pos.lon}&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto`;
    const res = await call('net.fetch', { url: `https://api.open-meteo.com/v1/forecast?${q}`, as: 'json' });
    const b = res.body;
    if (res.status !== 200 || typeof b?.current?.temperature_2m !== 'number') throw new Error('unexpected reply');
    cache.value = { at: Date.now(), pos, temp: b.current.temperature_2m, code: b.current.weather_code, hi: b.daily?.temperature_2m_max?.[0], lo: b.daily?.temperature_2m_min?.[0] };
    paint('Data from Open-Meteo.');
    push(cache.value);
  } catch (e) {
    // No permission, no signal or a bad reply: keep the last value (or a dash) and say so calmly.
    paint(e.code === 1 ? 'Allow location to see the weather here.' : 'Could not refresh. Showing the last reading.');
  }
}
refresh();
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
if (widget) document.body.addEventListener('click', () => { Promise.resolve(self.bb?.open?.()).catch(() => {}); });
