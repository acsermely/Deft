// Barebone agent entry point: loads the runtime motion module (toasts, dialogs), then wires the views to the host's state.
import '/_barebone/v1/motion.js';
import { request, onEvent } from './client.js';
import * as store from './store.js';
import * as tabs from './tabs.js';
import * as session from './session.js';
import * as chat from './chat.js';
import * as composer from './composer.js';
import * as pending from './pending.js';
import * as welcome from './welcome.js';
import * as notices from './notices.js';
import { refreshMenu } from './menu.js';
import { toast } from '/_barebone/v1/app.js';

const D = document;
const $ = (id) => D.getElementById(id);
const signin = $('signin');
const welcomeEl = $('welcome');
const chatEl = $('chat');
const dock = $('dock');
const composerEl = $('composer');

const seen = new Set();
let queued = false;
let lastDictErr = null;

function paint() {
  queued = false;
  const snap = store.get();
  if (!snap) return;
  const tab = store.currentTab();
  tabs.sync(snap);
  session.sync(snap);
  notices.syncRefused(snap);
  const mode = !snap.signedIn ? 'signin' : !tab || tab.empty ? 'welcome' : 'chat';
  signin.hidden = mode !== 'signin';
  welcomeEl.hidden = mode !== 'welcome';
  chatEl.hidden = mode !== 'chat';
  dock.hidden = mode !== 'chat';
  if (mode === 'signin') welcome.syncSignin(snap);
  if (mode === 'welcome') welcome.syncWelcome(tab, snap);
  if (mode === 'chat') {
    chat.sync(tab, snap);
    notices.syncAlerts(tab);
    const kind = pending.sync(tab);
    composerEl.hidden = kind !== null;
    composer.sync(tab, snap);
    // Looking at a tab with something unread clears it, as the sheet did on showing it.
    const key = `${tab.id}:${tab.unread}:${tab.pending}`;
    if ((tab.unread || tab.pending) && !D.hidden && !seen.has(key)) {
      seen.add(key);
      request('markSeen', { tabId: tab.id }).catch(() => undefined);
    }
  }
  if (snap.dictationError && snap.dictationError !== lastDictErr) toast(snap.dictationError, { tone: 'error' });
  lastDictErr = snap.dictationError;
  refreshMenu();
}

function schedule() {
  if (queued) return;
  queued = true;
  requestAnimationFrame(paint);
}

chat.init();
composer.init();
session.init();
notices.init();
store.onChange(schedule);
onEvent((msg) => store.apply(msg));
D.addEventListener('visibilitychange', () => { if (!D.hidden) { seen.clear(); schedule(); } });
// The host sends nothing until the page speaks.
let resyncing = false;
function resync() {
  if (resyncing) return;
  resyncing = true;
  request('state.get').then((d) => store.apply({ event: 'state', data: d })).catch(() => undefined).finally(() => { resyncing = false; });
}
store.onGap(resync);
resync();
