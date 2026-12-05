// bitchat crypto adapter — re-exports the pieces the app needs in one place.
// @noble/ed25519 v2 (proper ESM) and @noble/ciphers 2.4.0 (proper ESM) from CDN;
// X25519 is vendored locally in ./x25519.js.

import * as ed from 'https://cdn.jsdelivr.net/npm/@noble/ed25519@2.3.0/index.js';
import { chacha20poly1305 } from 'https://cdn.jsdelivr.net/npm/@noble/ciphers@2.4.0/chacha.js';
import { x25519 } from './x25519.js';

export { ed, chacha20poly1305, x25519 };
