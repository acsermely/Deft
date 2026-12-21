// The signed-out screen: sign in with OpenRouter (PKCE through auth.session) or paste a key. Outside Barebone there
// is no bridge, so it says so instead.
import { html, render } from '/_barebone/v1/dom.js';
import { inLauncher } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { signInWithOpenRouter } from './signin.js?v=17';
import { saveKey } from './keys.js?v=17';
import { state, emit } from './state.js?v=17';

const el = document.getElementById('signin');
let pasted = '';
let busy = false;
let shown = '';

async function finish(key) {
  await saveKey(key);
  state.signedIn = true;
  emit();
}

async function web() {
  busy = true;
  paint();
  try { await finish(await signInWithOpenRouter()); } catch (e) { if (e.code !== 'cancelled') toast(e.message || 'Sign-in failed. You can paste a key instead.', { tone: 'error' }); }
  busy = false;
  paint();
}

async function paste(e) {
  e.preventDefault();
  if (!pasted.trim()) return;
  try { await finish(pasted); pasted = ''; } catch (err) { toast(err.message || 'Could not store the key', { tone: 'error' }); }
}

function paint() {
  if (!inLauncher()) {
    render(el, html`<div class="bb-empty ag-signin"><bb-icon name="sparkles" aria-hidden="true"></bb-icon><h1 class="bb-title3">Open in Barebone</h1><p class="bb-subhead">This agent runs on your phone, inside the Barebone launcher, because it reads and edits your files through Barebone. Install it from the Store.</p></div>`);
    return;
  }
  render(el, html`<div class="bb-empty ag-signin"><bb-icon name="sparkles" aria-hidden="true"></bb-icon><h1 class="bb-title3">Sign in to use the agent</h1>
    <p class="bb-subhead">It talks to OpenRouter. Sign in there, or paste a key. The key is kept encrypted on this phone. The free model needs no credit.</p>
    <button class="bb-btn bb-btn-lg" data-primary type="button" ?disabled=${busy} @click=${web}>Sign in with OpenRouter</button>
    <form class="bb-stack ag-paste" @submit=${paste}><label class="bb-subhead" for="key">Or paste a key</label>
      <input class="bb-input" id="key" type="password" autocomplete="off" spellcheck="false" placeholder="sk-or-…" .value=${pasted} @input=${(e) => { pasted = e.target.value; }} />
      <button class="bb-btn" type="submit">Use this key</button></form></div>`);
}

export function sync() {
  const sig = `${inLauncher()}${busy}`;
  if (sig !== shown) { shown = sig; paint(); }
}
