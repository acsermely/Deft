// Agent: an assistant for your documents and files whose whole harness runs here in JavaScript on the public bridge.
import '/_barebone/v1/motion.js';
import { inLauncher } from '/_barebone/v1/bridge.js';
import { state, current, load, onChange, newChat } from './state.js?v=36';
import { hasStoredKey } from './keys.js?v=36';
import { init as initRuns, clearNotices } from './run.js?v=36';
import { runOf, busyIn } from './runs.js?v=36';
import * as chat from './view-chat.js?v=36';
import * as composer from './composer.js?v=36';
import * as pending from './view-pending.js?v=36';
import * as signin from './view-signin.js?v=36';
import * as alerts from './alerts.js?v=36';
import * as workspaces from './view-workspaces.js?v=36';
import * as proposal from './view-proposal.js?v=36';
import { reveal } from './reveal.js?v=36';
import { refreshStaged } from './develop.js?v=36';
import { openPreview } from './view-preview.js?v=36';
import { openSessions, openAccount, initSheets } from './sheets.js?v=36';

const $ = (id) => document.getElementById(id);
let queued = false;

function paint() {
  queued = false;
  const c = current();
  const mode = !state.loaded ? 'load' : !state.signedIn ? 'signin' : 'chat';
  $('signin').hidden = mode !== 'signin';
  $('chat').hidden = mode !== 'chat';
  $('dock').hidden = mode !== 'chat';
  $('wtabs').hidden = mode !== 'chat';
  $('title').textContent = mode === 'chat' && c ? c.title : 'Agent';
  $('title').disabled = mode !== 'chat';
  if (mode === 'signin') signin.sync();
  if (mode !== 'chat' || !c) return;
  workspaces.syncTabs();
  chat.sync();
  alerts.sync();
  proposal.sync();
  $('composer').hidden = pending.sync();
  composer.sync();
  const app = state.ws !== 'home';
  $('preview').hidden = !app;
  $('preview').disabled = busyIn(state.ws);
  if (app) $('preview').setAttribute('aria-label', `Preview ${state.ws}`);
  $('title').dataset.busy = runOf(c) ? 'true' : 'false';
}

function schedule() {
  if (!queued) { queued = true; requestAnimationFrame(paint); }
}

chat.init();
composer.init();
initSheets();
onChange(schedule);
$('history').addEventListener('click', openSessions);
$('title').addEventListener('click', openSessions);
$('settings').addEventListener('click', openAccount);
$('preview').addEventListener('click', () => { if (!busyIn(state.ws) && state.ws !== 'home') openPreview(state.ws); });
$('new').addEventListener('click', () => newChat());
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && inLauncher()) clearNotices();
  schedule();
});

// The launcher's agent bar opens this page with `#ask` or `#listen`; on an open page only the fragment changes, so a running
// answer goes on. The fragment is taken off again, or the next tap on the bar would change nothing.
function fromBar() {
  const what = location.hash.slice(1);
  if (what !== 'ask' && what !== 'listen') return;
  history.replaceState(history.state, '', location.pathname + location.search);
  if (state.loaded && state.signedIn) requestAnimationFrame(() => { paint(); composer.start(what); });
}
addEventListener('hashchange', fromBar);

(async () => {
  try {
    state.signedIn = await hasStoredKey();
    await load();
    initRuns();
  } finally { reveal(paint); }
  fromBar();
  if (state.ws !== 'home') refreshStaged(state.ws);
})();
