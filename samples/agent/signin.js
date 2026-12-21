// Sign-in with OpenRouter (OAuth PKCE) through auth.session, the same flow as the launcher's own agent
// (OpenRouterAuth.kt): auth.prepare gives the redirect, auth.start opens openrouter.ai in a Custom Tab and returns the
// redirect URL with the one-time code, then POST /auth/keys trades the code and PKCE verifier for the user's key.
// OpenRouter refuses a custom-scheme callback_url, so this asks for redirect: 'loopback' (http://localhost:<port>/cb/<nonce>,
// served once by the launcher).
// DEVICE-UNCHECKED (agent sign-in): check on a phone that OpenRouter shows Approve for the loopback callback_url and the
// app comes back with the code; "Paste a key" is the fallback.
import { call } from '/_barebone/v1/bridge.js';

const AUTH = 'https://openrouter.ai/auth';
const KEYS = 'https://openrouter.ai/api/v1/auth/keys';
const b64url = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const rand = (n) => b64url(crypto.getRandomValues(new Uint8Array(n)));

/** Must run from a tap handler: auth.start needs a recent tap. Resolves with the new key. */
export async function signInWithOpenRouter() {
  const { nonce, redirectUri } = await call('auth.prepare', { redirect: 'loopback' });
  const verifier = rand(32);
  const state = rand(16);
  const challenge = b64url(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier)));
  const q = new URLSearchParams({ callback_url: redirectUri, code_challenge: challenge, code_challenge_method: 'S256', state, key_label: 'Barebone Agent web app', expiration: 'never' });
  const { url } = await call('auth.start', { url: `${AUTH}?${q}`, nonce });
  const back = new URL(url);
  const err = back.searchParams.get('error');
  if (err) throw new Error(back.searchParams.get('error_description') || 'Sign-in was cancelled.');
  const gotState = back.searchParams.get('state');
  if (gotState && gotState !== state) throw new Error('Sign-in was refused: the answer did not match this request.');
  const code = back.searchParams.get('code');
  if (!code) throw new Error('OpenRouter did not return a code.');
  const res = await fetch(KEYS, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ code, code_verifier: verifier, code_challenge_method: 'S256' }),
  });
  if (!res.ok) throw new Error(`OpenRouter sign-in failed (HTTP ${res.status}).`);
  const data = await res.json();
  if (!data.key) throw new Error('OpenRouter did not return a key.');
  return data.key;
}
