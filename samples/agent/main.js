// Agent: an assistant for your documents and files whose whole harness runs here in JavaScript on the public bridge.
import '/_barebone/v1/motion.js';
import { call, inLauncher } from '/_barebone/v1/bridge.js';
import { state, current, load, onChange, newChat } from './state.js?v=23';
import { hasStoredKey } from './keys.js?v=23';
import { run } from './run.js?v=23';
import * as chat from './view-chat.js?v=23';
import * as composer from './composer.js?v=23';
import * as pending from './view-pending.js?v=23';
import * as signin from './view-signin.js?v=23';
import * as alerts from './alerts.js?v=23';
import * as workspaces from './view-workspaces.js?v=23';
import * as proposal from './view-proposal.js?v=23';
import { reveal } from './reveal.js?v=23';
import { refreshStaged } from './develop.js?v=23';
import { openPreview } from './view-preview.js?v=23';
import { openSessions, openAccount, initSheets } from './sheets.js?v=23';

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
  $('preview').disabled = run.busy;
  if (app) $('preview').setAttribute('aria-label', `Preview ${state.ws}`);
  $('title').dataset.busy = run.busy ? 'true' : 'false';
}

function schedule() {
  if (!queued) { queued = true; requestAnimationFrame(paint); }
}

chat.init();
composer.init();
initSheets();
onChange(schedule);
$('history').addEventListener('click', openSessions);
$('settings').addEventListener('click', openAccount);
$('preview').addEventListener('click', () => { if (!run.busy && state.ws !== 'home') openPreview(state.ws); });
$('new').addEventListener('click', () => { if (!run.busy) newChat(); });
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && inLauncher()) call('notifications.cancel', { id: 'agent-turn' }).catch(() => undefined);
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
  } finally { reveal(paint); }
  fromBar();
  if (state.ws !== 'home') refreshStaged(state.ws);
})();
