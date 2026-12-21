// Run Tracker: records runs with the screen off, and keeps them on this phone.
import '/_barebone/v1/motion.js';
import { on, inLauncher } from '/_barebone/v1/bridge.js';
import { confirm, interval } from '/_barebone/v1/app.js';
import { store } from '/_barebone/v1/store.js';
import { state, start, stop, onFix, onStopped, onChange } from './recorder.js';
import { recover, listRuns, removeRun } from './runs.js';
import { showLive, showRuns, showRun } from './view.js';

const $ = (id) => document.getElementById(id);
const settings = store('run-tracker', { map: false });
let open = null;
let phase = '';

function openRun(r) {
  open = r;
  showRun(r, settings.value.map);
  $('sheet').showModal();
}
function paint() {
  showLive(state, settings.value.map);
  // The list changes only when a run ends.
  if (phase !== state.phase) showRuns(listRuns(), openRun);
  phase = state.phase;
}

recover();
onChange(paint);
$('start').addEventListener('click', start);
$('stop').addEventListener('click', stop);
$('useMap').checked = settings.value.map;
$('useMap').addEventListener('change', () => { settings.value = { map: $('useMap').checked }; paint(); });
$('delete').addEventListener('click', async () => {
  if (!open || !(await confirm('Delete this run?', { destructive: true, ok: 'Delete' }))) return;
  removeRun(open.startedAt);
  $('sheet').close();
  showRuns(listRuns(), openRun);
});
if (inLauncher()) {
  on('location.fix', onFix);
  on('foreground.stopped', onStopped);
} else {
  state.note = 'Open in Barebone to record a run.';
  $('start').disabled = true;
}
interval(() => { if (state.phase === 'running') paint(); }, 1000);
paint();
// Opens without the internet too: see sw.js.
if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => undefined);
