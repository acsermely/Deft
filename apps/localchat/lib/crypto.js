// bitchat crypto adapter — re-exports the pieces the app needs in one place.
// @noble/ed25519 2.3.0 and @noble/ciphers 2.4.0 (both MIT, Paul Miller) are vendored unmodified under ./noble/ so the
// site serves every byte of its crypto itself and does not depend on a CDN. They are byte-identical to the jsDelivr
// npm files with these sha384 digests (check with `openssl dgst -sha384 -binary <file> | base64`):
//   noble/ed25519.js          @noble/ed25519@2.3.0/index.js   toUJ73FcXrOooIxNdgqnPMePTV/vWzR5bZICem8NbGvvAPkicLk2E/x8rXyny0Sn
//   noble/ciphers/chacha.js   @noble/ciphers@2.4.0/chacha.js  1XdNrxbJu5IW27NYM8Z/7Df0DEAgoEcDXFrNtDGJ13eu8nofZD5ZOHu4pNzrXP1y
//   noble/ciphers/_arx.js                                     LW7ggEwzPfvyOCVexM2MBQhIuAl8PFrnmVhq1KPmEY0sTOEjQj+OBJSPrOm8c/nT
//   noble/ciphers/_poly1305.js                                viQ0mvxrAaVnVuhBz70ly6SxrGrNnUfbGaO0dEUmeERjzULofPstKjpgkVRa3pgi
//   noble/ciphers/utils.js                                    NbF/rues8R4SC8wEPnOmyICFQnHS8ruOFbBIiQpQqOMweba3z3kM9V765OAn8lOY
// X25519 is vendored locally in ./x25519.js.

import * as ed from './noble/ed25519.js';
import { chacha20poly1305 } from './noble/ciphers/chacha.js';
import { x25519 } from './x25519.js';

export { ed, chacha20poly1305, x25519 };
