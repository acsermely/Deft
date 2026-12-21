// Run Tracker recorder: starts and stops the foreground service and the location watch, and adds each fix to the run.
// Fixes and the end of the service arrive as bridge events (see main.js).
import { call, inLauncher } from '/_barebone/v1/bridge.js';
import { newRun, addFix, kmText, timeText } from './track.js';
import { saveCurrent, finishRun } from './runs.js';

export const state = { phase: 'idle', run: null, watchId: null, note: '' };
let changed = () => undefined;
export const onChange = (fn) => { changed = fn; };

const REASONS = {
  not_granted: 'Location is off for Run Tracker. Allow it in Barebone settings, under Run Tracker.',
  os_permission_missing: "Allow Location and Notifications for Barebone in Android's settings.",
};
const set = (values) => { Object.assign(state, values); changed(); };

export async function start() {
  if (state.phase !== 'idle' || !inLauncher()) return;
  set({ phase: 'starting', note: '' });
  try {
    await call('foreground.start', { type: 'location', title: 'Recording your run', text: '0.00 km' });
    const { watchId } = await call('location.watchBackground', { intervalMs: 10000, minDistanceM: 5 });
    const run = newRun(Date.now());
    saveCurrent(run);
    set({ phase: 'running', run, watchId });
  } catch (e) {
    call('foreground.stop').catch(() => undefined);
    set({ phase: 'idle', run: null, watchId: null, note: REASONS[e.code] || e.message || 'Could not start' });
  }
}

export function onFix(fix) {
  if (state.phase !== 'running' || fix?.watchId !== state.watchId) return;
  const run = addFix(state.run, fix);
  if (run === state.run) return;
  let note = '';
  try { saveCurrent(run); } catch (e) { note = 'The phone is out of space for this run. Stop to keep what is recorded.'; }
  set({ run, note });
  call('foreground.update', { text: `${kmText(run.metres)} km · ${timeText(Date.now() - run.startedAt)}` }).catch(() => undefined);
}

// Ends the run once, whoever asks first: the Stop button here, or Stop in the notification.
function finish(why) {
  if (state.phase !== 'running') return;
  let note = why;
  try {
    if (!finishRun(state.run, Date.now())) note = 'No distance was recorded, so the run was not saved.';
  } catch (e) { note = 'Could not save the run: the phone is out of space.'; }
  set({ phase: 'idle', run: null, watchId: null, note });
}
export function stop() {
  const { watchId } = state;
  finish('');
  if (watchId) call('location.watchStop', { watchId }).catch(() => undefined);
  call('foreground.stop').catch(() => undefined);
}
export const onStopped = (p) => finish(p?.reason === 'revoked' ? 'Recording ended because a permission was turned off.' : '');
