// Run Tracker storage: the run being recorded and the finished ones, on this phone only.
// Raw localStorage on purpose: a route only grows, and store() rewrites its whole value on every save
// (skill persistence recipe, "Append-heavy data"). Finished routes are thinned, so hundreds of runs fit.
import { thin, metres } from './track.js';

const CURRENT = 'run-tracker.current';
const RUNS = 'run-tracker.runs';
const OLD = 'run-tracker.track';
const ROUTE_POINTS = 300;

function read(key) {
  // bb-allow FL403: growing route, see above
  try { return JSON.parse(localStorage.getItem(key)); } catch (e) { return null; }
}
function write(key, value) {
  // bb-allow FL403: growing route, see above
  if (value === null) localStorage.removeItem(key);
  // bb-allow FL403: growing route, see above
  else localStorage.setItem(key, JSON.stringify(value));
}

export const saveCurrent = (run) => write(CURRENT, run);
export const listRuns = () => { const list = read(RUNS); return Array.isArray(list) ? list : []; };
export const removeRun = (startedAt) => write(RUNS, listRuns().filter((r) => r.startedAt !== startedAt));

/** Moves a run to the finished ones, newest first. False when it holds no distance to keep. */
export function finishRun(run, endedAt) {
  const keep = run.points.length > 1;
  if (keep) {
    const done = { startedAt: run.startedAt, endedAt, metres: Math.round(run.metres), points: thin(run.points, ROUTE_POINTS).map((p) => [p[0], p[1]]) };
    write(RUNS, [done, ...listRuns().filter((r) => r.startedAt !== done.startedAt)]);
  }
  write(CURRENT, null);
  return keep;
}

/** On start: a run the phone cut off is kept up to its last point, and so is the one route of the first version. */
export function recover() {
  const cut = read(CURRENT);
  if (cut?.points) finishRun(cut, cut.points[cut.points.length - 1]?.[2] ?? cut.startedAt);
  const old = read(OLD);
  if (Array.isArray(old)) {
    const points = old.filter((p) => Number.isFinite(p?.lat) && Number.isFinite(p?.lng)).map((p) => [p.lat, p.lng, p.time]);
    const total = points.reduce((sum, p, i) => (i ? sum + metres(points[i - 1], p) : 0), 0);
    if (points.length > 1) finishRun({ startedAt: points[0][2], metres: total, points }, points[points.length - 1][2]);
    write(OLD, null);
  }
}
