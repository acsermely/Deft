// Run Tracker maths: which fixes count, distance, time and pace, and the route on a map. No storage and no page here.
const MAX_ACCURACY_M = 50;
const MAX_SPEED_MS = 12;
const MAX_POINTS = 2000;

/** A run: when it started, its metres so far and its points as [lat, lng, time]. */
export const newRun = (now) => ({ startedAt: now, metres: 0, points: [] });

// Great-circle distance in metres between two points.
export function metres(a, b) {
  const rad = Math.PI / 180;
  const dLat = (b[0] - a[0]) * rad;
  const dLng = (b[1] - a[1]) * rad;
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(a[0] * rad) * Math.cos(b[0] * rad) * Math.sin(dLng / 2) ** 2;
  return 2 * 6371000 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** The run with this fix added, or the same run when the fix is too vague, a wobble while standing, or a GPS jump. */
export function addFix(run, fix) {
  const accuracy = Number.isFinite(fix.accuracy) ? fix.accuracy : 10;
  if (!Number.isFinite(fix.lat) || !Number.isFinite(fix.lng) || accuracy > MAX_ACCURACY_M) return run;
  const point = [Number(fix.lat.toFixed(5)), Number(fix.lng.toFixed(5)), fix.time];
  const last = run.points[run.points.length - 1];
  if (!last) return { ...run, points: [point] };
  const step = metres(last, point);
  if (step < Math.max(5, accuracy / 2)) return run;
  if (step / Math.max(1, (point[2] - last[2]) / 1000) > MAX_SPEED_MS) return run;
  let points = [...run.points, point];
  // A long run keeps its whole route with fewer points; the distance is counted once, so it does not shrink.
  if (points.length > MAX_POINTS) points = thin(points, MAX_POINTS / 2);
  return { ...run, points, metres: run.metres + step };
}

/** At most `max` points spread over the route, with the first and the last. */
export function thin(points, max) {
  if (points.length <= max) return points;
  return Array.from({ length: max }, (_, i) => points[Math.round((i * (points.length - 1)) / (max - 1))]);
}

export const kmText = (m) => (m / 1000).toFixed(2);
export function timeText(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  const two = (n) => String(n).padStart(2, '0');
  return s >= 3600 ? `${Math.floor(s / 3600)}:${two(Math.floor(s / 60) % 60)}:${two(s % 60)}` : `${Math.floor(s / 60)}:${two(s % 60)}`;
}
/** Minutes and seconds for a kilometre; a dash until the distance says something. */
export const paceText = (m, ms) => (m < 50 ? '–' : timeText((ms * 1000) / m));

const SIZE = 300;
const TILE = 128;
const mercator = ([lat, lng]) => [(lng + 180) / 360, (1 - Math.asinh(Math.tan((lat * Math.PI) / 180)) / Math.PI) / 2];

/** The route in a 300 by 300 box, and the OpenStreetMap tiles under it. Null without points. */
export function layout(points) {
  if (!points.length) return null;
  const flat = points.map(mercator);
  const xs = flat.map((p) => p[0]);
  const ys = flat.map((p) => p[1]);
  const box = [Math.min(...xs), Math.max(...xs), Math.min(...ys), Math.max(...ys)];
  const span = Math.max(box[1] - box[0], box[3] - box[2]);
  let zoom = 17;
  while (zoom > 2 && span * TILE * 2 ** zoom > SIZE - 40) zoom--;
  const world = TILE * 2 ** zoom;
  const left = ((box[0] + box[1]) / 2) * world - SIZE / 2;
  const top = ((box[2] + box[3]) / 2) * world - SIZE / 2;
  const at = flat.map(([x, y]) => [(x * world - left).toFixed(1), (y * world - top).toFixed(1)]);
  const tiles = [];
  for (let x = Math.floor(left / TILE); x * TILE < left + SIZE; x++) {
    for (let y = Math.floor(top / TILE); y * TILE < top + SIZE; y++) {
      tiles.push({ x: x * TILE - left, y: y * TILE - top, size: TILE, url: `https://tile.openstreetmap.org/${zoom}/${x}/${y}.png` });
    }
  }
  return { line: at.map((p) => p.join(',')).join(' '), here: at[at.length - 1], tiles };
}
