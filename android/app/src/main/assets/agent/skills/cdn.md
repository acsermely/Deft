# CDN libraries (my-apps only)

No build step and no package manager. Import a library straight from its https CDN URL, as in any browser. The app's CSP allows scripts, styles, fonts and images from any https origin, so nothing needs declaring.

```js
// main.js: works unchanged in a desktop browser and in the launcher
import * as THREE from 'https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.module.min.js';
```

## Rules
- Pin a version in the URL (`name@1.2.3`) so the code cannot change under the app.
- Use single-file ES module builds: `*.module.min.js`, `dist/*.esm.js`, `*.mjs`. UMD/CommonJS builds (`require`, `module.exports`) do not work as modules.
- Bare imports inside a library (three's addons do `import ... from 'three'`) fail: inline import maps are blocked by the CSP. Use a CDN that rewrites them to full URLs, such as `https://esm.sh/three@0.160.0/examples/jsm/controls/OrbitControls.js`.
- Only `https:`. `http:` and protocol-relative (`//cdn...`) imports fail lint (FL001) and are blocked.
- The library is fetched from the network like any web page's: offline, the app cannot load it. If it must work offline, copy a small library into the app, or save it with a service worker (`docs_read path=barebone-design/references/recipes/offline.md`).
- Library code runs with this app's permissions. Prefer well-known CDNs and pinned versions.
