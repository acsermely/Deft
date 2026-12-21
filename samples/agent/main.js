// Agent: an assistant for your documents and files whose whole harness runs here in JavaScript on the public bridge.
import '/_barebone/v1/motion.js';
import { call, inLauncher } from '/_barebone/v1/bridge.js';
import { state, current, load, onChange, newChat } from './state.js?v=18';
import { hasStoredKey } from './keys.js?v=18';
import { run } from './run.js?v=18';
import * as chat from './view-chat.js?v=18';
import * as composer from './composer.js?v=18';
import * as pending from './view-pending.js?v=18';
import * as signin from './view-signin.js?v=18';
import * as alerts from './alerts.js?v=18';
import * as workspaces from './view-workspaces.js?v=18';
import * as proposal from './view-proposal.js?v=18';
import { refreshStaged, previewNow } from './develop.js?v=18';
import { openSessions, openAccount, initSheets } from './sheets.js?v=18';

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
// Preview needs a real tap, so it calls the bridge straight from the click handler.
$('preview').addEventListener('click', () => { if (!run.busy && state.ws !== 'home') previewNow(state.ws); });
$('new').addEventListener('click', () => { if (!run.busy) newChat(); });
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && inLauncher()) call('notifications.cancel', { id: 'agent-turn' }).catch(() => undefined);
  schedule();
});

(async () => {
  state.signedIn = await hasStoredKey();
  await load();
  if (state.ws !== 'home') refreshStaged(state.ws);
})();
