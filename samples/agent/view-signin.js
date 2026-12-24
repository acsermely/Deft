// The signed-out screen: sign in with OpenRouter (PKCE through auth.session) or paste a key. Outside Barebone there
// is no bridge, so it says so instead.
import { html, render } from '/_barebone/v1/dom.js';
import { inLauncher } from '/_barebone/v1/bridge.js';
import { toast } from '/_barebone/v1/app.js';
import { signInWithOpenRouter } from './signin.js?v=38';
import { saveKey } from './keys.js?v=38';
import { state, emit, useModel } from './state.js?v=38';
import { DEFAULT_MODEL, FREE_MODEL } from './models.js?v=38';
import { onlyFree } from './api.js?v=38';
import { mark } from './mark.js?v=38';

const el = document.getElementById('signin');
let pasted = '';
let busy = false;
let shown = '';

async function finish(key) {
  await saveKey(key);
  // Without credit the usual model would refuse the very first message. A model the user picked is left alone.
  if (state.settings.model === DEFAULT_MODEL && await onlyFree(key.trim())) useModel(FREE_MODEL);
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
    render(el, html`<div class="bb-empty ag-signin">${mark('ag-mark-lg')}<h1 class="bb-title3">Open in Barebone</h1><p class="bb-subhead">This agent runs on your phone, inside the Barebone launcher, because it builds apps and edits files there. Install it from the Store.</p></div>`);
    return;
  }
  render(el, html`<div class="bb-empty ag-signin">${mark('ag-mark-lg')}<h1 class="bb-title3">Sign in to start building</h1>
    <p class="bb-subhead">The Agent uses AI models from OpenRouter. An account is free, and without credit you start on free models, which may use your prompts for training. Your key stays encrypted on this phone.</p>
    <button class="bb-btn bb-btn-lg" data-primary type="button" ?disabled=${busy} @click=${web}>Sign in with OpenRouter</button>
    <form class="bb-stack ag-paste" @submit=${paste}><label class="bb-subhead" for="key">Or paste a key</label>
      <input class="bb-input" id="key" type="password" autocomplete="off" spellcheck="false" placeholder="sk-or-…" .value=${pasted} @input=${(e) => { pasted = e.target.value; }} />
      <button class="bb-btn" type="submit">Use this key</button></form></div>`);
}

export function sync() {
  const sig = `${inLauncher()}${busy}`;
  if (sig !== shown) { shown = sig; paint(); }
}
