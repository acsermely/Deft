// Weather: the current temperature and today's range where you are, from Open-Meteo. The position comes from the
// standard geolocation API (rounded to 2 decimals, about a kilometre) and the reading is cached for 15 minutes.
// No IP lookup and no background run.
import '/_barebone/v1/motion.js';
import { store } from '/_barebone/v1/store.js';
const MAX_AGE_MS = 15 * 60 * 1000;
const NONE = '—'; const $ = (id) => document.getElementById(id);
const cache = store('weather', { at: 0, pos: null, temp: null, code: null, hi: null, lo: null });
const WORDS = [[0, 'Clear'], [2, 'Partly cloudy'], [3, 'Overcast'], [48, 'Fog'], [57, 'Drizzle'], [67, 'Rain'], [77, 'Snow'], [82, 'Rain showers'], [86, 'Snow showers'], [99, 'Thunderstorm']];
const word = (c) => (WORDS.find(([max]) => c <= max) || [0, NONE])[1];
const deg = (t) => (typeof t === 'number' ? `${Math.round(t)}°` : NONE);
function paint(note) {
  const d = cache.value;
  $('big').textContent = deg(d.temp);
  $('cond').textContent = d.code === null ? NONE : word(d.code);
  $('range').textContent = typeof d.hi === 'number' ? `High ${deg(d.hi)}  Low ${deg(d.lo)}` : '';
  if (note) $('note').textContent = note;
}
function position() {
  if (cache.value.pos && Date.now() - cache.value.at < MAX_AGE_MS) return Promise.resolve(cache.value.pos);
  return new Promise((resolve, reject) => {
    if (!navigator.geolocation) return reject(new Error('no geolocation'));
    navigator.geolocation.getCurrentPosition(
      (p) => resolve({ lat: Math.round(p.coords.latitude * 100) / 100, lon: Math.round(p.coords.longitude * 100) / 100 }),
      reject, { maximumAge: 600000, timeout: 15000 });
  });
}
async function refresh() {
  paint();
  if (Date.now() - cache.value.at < MAX_AGE_MS && cache.value.temp !== null) return;
  try {
    const pos = await position();
    const q = `latitude=${pos.lat}&longitude=${pos.lon}&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto`;
    const res = await fetch(`https://api.open-meteo.com/v1/forecast?${q}`);
    const b = res.ok ? await res.json() : null;
    if (typeof b?.current?.temperature_2m !== 'number') throw new Error('unexpected reply');
    cache.value = { at: Date.now(), pos, temp: b.current.temperature_2m, code: b.current.weather_code, hi: b.daily?.temperature_2m_max?.[0], lo: b.daily?.temperature_2m_min?.[0] };
    paint('Data from Open-Meteo.');
  } catch (e) {
    // No permission, no signal or a bad reply: keep the last value (or a dash) and say so calmly.
    paint(e.code === 1 ? 'Allow location to see the weather here.' : 'Could not refresh. Showing the last reading.');
  }
}
refresh();
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
