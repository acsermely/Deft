package app.barebone.webview

// DEVICE-UNCHECKED (CSP of agent-made apps): built and unit-tested, but the developer has not checked it on a real
// device yet. Check: an agent-made app fetches a feed from any https origin, imports a library from a CDN URL and
// shows a remote image; a WASM app runs only with the wasm grant.
// Remove this note once checked.
/**
 * What one local-origin app's CSP is built from. Compared by value: a change means the page must reload.
 * Agent-made apps may reach any https origin, like a website, so the only switch is [wasm]: `wasm` declared
 * **and** granted adds `'wasm-unsafe-eval'`.
 */
data class CspPolicy(val wasm: Boolean = false)

/**
 * The one place that turns a [CspPolicy] into the header string of an app the launcher serves from local files
 * (agent-made apps). Installed websites keep their own CSP. Pure: unit tested on exact output in `CspBuilderTest`.
 *
 * Network rule: scripts, styles, fonts, images, media, frames and connections may come from the app's own origin
 * or any `https:` (`wss:`) origin. Workers and service workers stay same-origin. No plugins, no `<base>`, no form
 * posts, no framing by others, and Trusted Types on (see [ScriptUrlPolicy]).
 */
object CspBuilder {
    /**
     * @param extraScript appended verbatim to `script-src`; only the host's own script hashes (`" 'sha256-…'"`),
     *   never app input.
     */
    fun build(policy: CspPolicy, extraScript: String = ""): String {
        val wasm = if (policy.wasm) " 'wasm-unsafe-eval'" else ""
        // Script URLs are a Trusted Types sink (`navigator.serviceWorker.register('./sw.js')`, a library loading more
        // modules at run time). The host creates a `default` policy that passes same-origin and https URLs only
        // (ScriptUrlPolicy); the CSP must allow that one extra policy name.
        return buildString {
            append("default-src 'none'; script-src 'self' https:$extraScript$wasm; style-src 'self' https:; ")
            append("img-src 'self' data: blob: https:; font-src 'self' https:; media-src 'self' blob: mediastream: https:; ")
            append("connect-src 'self' https: wss:; worker-src 'self'; ")
            append("manifest-src 'none'; object-src 'none'; frame-src https:; child-src 'none'; ")
            append("frame-ancestors 'none'; base-uri 'none'; form-action 'none'; ")
            append("require-trusted-types-for 'script'; trusted-types barebone default")
        }
    }
}

/**
 * The Trusted Types policies every local-origin page gets at document start (the host's window, the agent preview,
 * apps.verify, background runs, the keyboard, the live wallpaper and agent tools): the `barebone` HTML policy that
 * /_barebone/v1/dom.js uses for `html`/`render`, then the `default` script URL policy. They are one snippet so no
 * page kind can get one without the other.
 */
object LocalPagePolicies {
    val js: String get() = BareboneHtmlPolicy.js + ScriptUrlPolicy.js
}

/**
 * The single `barebone` Trusted Types policy, handed to dom.js through a one-shot handshake (`__bareboneTT`). Page
 * code cannot reach it after that, and cannot create another `barebone` policy.
 */
object BareboneHtmlPolicy {
    val js: String = """
(function(){
  try {
    if (window.trustedTypes && !('__bareboneTT' in window)) {
      var barebonePolicy = trustedTypes.createPolicy('barebone', {
        createHTML: function (s) { return String(s); }
      });
      Object.defineProperty(window, '__bareboneTT', {
        configurable: false,
        enumerable: false,
        writable: false,
        value: function () { var p = barebonePolicy; barebonePolicy = null; return p; }
      });
    }
  } catch (e) {}
})();
"""
}

/**
 * The Trusted Types `default` policy of a local-origin app, added to the host's document-start script (app origin
 * only, before any page script, so page code cannot create its own `default`). It answers only `createScriptURL`,
 * and only for a URL on the page's own origin (a service worker or worker script) or an `https:` URL (a library a
 * script loads at run time). Every other string is refused, so HTML and script sinks stay closed.
 */
object ScriptUrlPolicy {
    val js: String = """
(function(){
  try {
    if (!window.trustedTypes || trustedTypes.defaultPolicy) return;
    var ok = function (u) {
      var x;
      try { x = new URL(String(u), location.href); } catch (e) { return false; }
      if (x.username || x.password) return false;
      return x.origin === location.origin || x.protocol === 'https:';
    };
    trustedTypes.createPolicy('default', {
      createScriptURL: function (u) { return ok(u) ? String(u) : null; }
    });
  } catch (e) {}
})();
"""
}
