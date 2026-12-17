package app.barebone.webview

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.modules.NetFetchClient
import app.barebone.bridge.BridgeShapes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The verify sandbox's `net.fetch`: the page's call is answered by the real [NetFetchClient] for any
 * public https URL when [open] (the agent's web setting is on), and refused otherwise. The page reaches it through a WebView
 * message port that only the app's origin may use ([WebViewCompat.addWebMessageListener]); every
 * other bridge method stays a stub or answers from the agent's mocks ([stubJs]). Fetched content is
 * untrusted, so the verify output says so.
 */
class VerifyNet(
    private val open: Boolean,
    private val onActivity: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicInteger(0)
    private val calls = AtomicInteger(0)

    /** Hosts the page fetched from during this sandbox run. */
    val hosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun inFlight(): Int = inFlight.get()

    /** False when the WebView has no web message listener; the page then sees the stub's "unavailable". */
    fun attach(view: WebView, origin: String): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        WebViewCompat.addWebMessageListener(view, CHANNEL, setOf(origin)) { _, message, _, _, reply ->
            onMessage(message, reply)
        }
        return true
    }

    fun close() {
        scope.cancel()
    }

    private fun onMessage(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        val msg = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull() ?: return
        val id = msg.optInt("id", 0)
        val method = msg.optString("method")
        val args = runCatching { Json.parseToJsonElement(msg.optString("args", "{}")) as? JsonObject }
            .getOrNull() ?: JsonObject(emptyMap())
        onActivity()
        if (method != METHOD) {
            scope.launch { send(reply, id, BridgeOutcome.Err("unsupported", "not available in the verify sandbox")) }
            return
        }
        if (calls.incrementAndGet() > MAX_CALLS) {
            scope.launch { send(reply, id, BridgeOutcome.Err("rate_limited", "at most $MAX_CALLS fetches per verify run")) }
            return
        }
        inFlight.incrementAndGet()
        scope.launch {
            try {
                val outcome = when (val parsed = NetFetchClient.parse(args)) {
                    is NetFetchClient.Parsed.Bad -> BridgeOutcome.Err("invalid_args", parsed.message)
                    is NetFetchClient.Parsed.Ok -> {
                        hosts.add(parsed.args.target.host)
                        NetFetchClient.fetch(
                            parsed.args.target,
                            parsed.args.method,
                            parsed.args.mode,
                            parsed.args.headers,
                            emptyList(),
                            open = open,
                            local = false,
                        )
                    }
                }
                send(reply, id, outcome)
            } finally {
                inFlight.decrementAndGet()
                onActivity()
            }
        }
    }

    private suspend fun send(reply: JavaScriptReplyProxy, id: Int, outcome: BridgeOutcome) {
        val text = when (outcome) {
            is BridgeOutcome.Ok -> buildJsonObject {
                put("id", JsonPrimitive(id))
                put("ok", JsonPrimitive(true))
                put("value", outcome.value)
            }
            is BridgeOutcome.Err -> buildJsonObject {
                put("id", JsonPrimitive(id))
                put("ok", JsonPrimitive(false))
                put("code", JsonPrimitive(outcome.code))
                put("message", JsonPrimitive(outcome.message))
            }
        }
        withContext(Dispatchers.Main) {
            runCatching { reply.postMessage(text.toString()) }
        }
    }

    companion object {
        const val CHANNEL = "__bareboneVerifyNet"
        const val METHOD = "net.fetch"

        /** A looping page cannot hammer the origin during one sandbox run. */
        const val MAX_CALLS = 12

        /**
         * Document-start stub; [configJs] is [VerifyScript.bridgeConfigJs]. `allowed` mirrors a granted app, so
         * `has()` takes the granted path; mocked methods answer from the config, `net.fetch` goes through [CHANNEL],
         * the rest resolve {}. Listeners are kept per event and calls are logged in `window.__bareboneVerify`, so
         * scripted steps can emit events and the output can show which methods the page asked for. Like the real
         * bridge (BridgeArgs.validate), a call with an argument its shape does not list, or without a required one,
         * rejects with `invalid_args`: [SHAPES_JS] carries each method's `[args, required]` from [BridgeShapes].
         * Like the real client, `{"${'$'}bytes": base64}` in a mock or an emitted payload reaches the page as a
         * Uint8Array, and a rejection carries a typed `name` next to its `code` (BridgeErrors.nameFor).
         */
        fun stubJs(configJs: String): String = """
            (function(cfg, shapes){
              if (window.barebone) return;
              var seq = 0, waiting = {}, hooked = false, subs = Object.create(null), mocks = cfg.mocks || {};
              var NAMES = {not_granted: 'NotAllowedError', denied: 'NotAllowedError', os_permission_missing: 'NotAllowedError',
                role_missing: 'NotAllowedError', origin_mismatch: 'NotAllowedError', needs_foreground: 'NotAllowedError',
                unsupported: 'NotSupportedError', unavailable: 'UnavailableError', in_use: 'UnavailableError',
                network_error: 'UnavailableError', bridge_not_ready: 'UnavailableError', invalid_args: 'InvalidArgumentError',
                cancelled: 'AbortError'};
              function named(err, code) { err.code = code; err.name = NAMES[code] || 'OperationError'; return err; }
              function bytes(v) {
                if (Array.isArray(v)) return v.map(bytes);
                if (v && typeof v === 'object') {
                  var k = Object.keys(v);
                  if (k.length === 1 && k[0] === '${'$'}bytes' && typeof v[k[0]] === 'string') {
                    var s = atob(v[k[0]]), u = new Uint8Array(s.length);
                    for (var i = 0; i < s.length; i++) u[i] = s.charCodeAt(i);
                    return u;
                  }
                  k.forEach(function (x) { v[x] = bytes(v[x]); });
                }
                return v;
              }
              var V = {calls: [], more: 0,
                count: function (e) { return subs[e] ? subs[e].length : 0; },
                emit: function (e, data) {
                  (subs[e] || []).slice().forEach(function (fn) {
                    try { fn(bytes(JSON.parse(JSON.stringify(data)))); }
                    catch (x) { if (self.reportError) self.reportError(x); else setTimeout(function () { throw x; }); }
                  });
                }};
              try { Object.defineProperty(window, '__bareboneVerify', {value: V}); } catch (e) {}
              function log(m, args) {
                if (V.calls.length >= 30) { V.more++; return; }
                var a; try { a = JSON.stringify(args === undefined ? {} : args); } catch (e) { a = '?'; }
                a = String(a); if (a.length > 80) a = a.slice(0, 80) + '…';
                V.calls.push(String(m).slice(0, 64) + ' ' + a);
              }
              function onReply(ev) {
                var m; try { m = JSON.parse(ev.data); } catch (e) { return; }
                var w = waiting[m.id]; if (!w) return; delete waiting[m.id];
                if (m.ok) { w.resolve(m.value); }
                else { w.reject(named(new Error(m.message || 'failed'), m.code)); }
              }
              function argProblem(m, args) {
                if (!Object.prototype.hasOwnProperty.call(shapes, m)) return null;
                var takes = shapes[m][0], need = shapes[m][1], a = args && typeof args === 'object' ? args : {};
                for (var k in a) {
                  if (!Object.prototype.hasOwnProperty.call(a, k) || a[k] === undefined) continue;
                  if (takes.indexOf(k) < 0) {
                    return takes.length ? m + ' has no argument "' + k + '"; it takes ' + takes.join(', ') : m + ' takes no arguments, not "' + k + '"';
                  }
                }
                for (var i = 0; i < need.length; i++) if (a[need[i]] === undefined || a[need[i]] === null) return 'missing ' + need[i];
                return null;
              }
              function call(method, args) {
                return new Promise(function (resolve, reject) {
                  var c = window.__bareboneVerifyNet;
                  if (!c) { reject(new Error('network is not available in the verify sandbox')); return; }
                  var id = ++seq; waiting[id] = {resolve: resolve, reject: reject};
                  if (!hooked) { c.onmessage = onReply; hooked = true; }
                  c.postMessage(JSON.stringify({id: id, method: method, args: args || {}}));
                });
              }
              window.barebone = {
                ready: Promise.resolve(), allowed: new Set(cfg.allowed || []), platform: 'android',
                supports: function (id) { return Object.prototype.hasOwnProperty.call(shapes, String(id)); },
                capabilities: function () { return Promise.resolve([]); },
                invoke: function (m, args) {
                  self.__bareboneCalls = (self.__bareboneCalls || 0) + 1;
                  log(m, args);
                  var bad = argProblem(m, args);
                  if (bad) return Promise.reject(named(new Error(bad), 'invalid_args'));
                  if (Object.prototype.hasOwnProperty.call(mocks, m)) {
                    var r = mocks[m];
                    if (r.error) return Promise.reject(named(new Error(r.error.message), r.error.code));
                    return Promise.resolve(bytes(JSON.parse(JSON.stringify(r.value === undefined ? null : r.value))));
                  }
                  return m === 'net.fetch' ? call(m, args) : Promise.resolve({});
                },
                subscribe: function (event, fn) {
                  if (typeof fn !== 'function') return function () {};
                  var l = subs[event] || (subs[event] = []);
                  l.push(fn);
                  return function () { var i = l.indexOf(fn); if (i >= 0) l.splice(i, 1); };
                }
              };
            })($configJs, $SHAPES_JS);
        """

        /** `{method: [args, required]}` for every method in [BridgeShapes], as a JS object literal. */
        private val SHAPES_JS: String by lazy {
            buildJsonObject {
                for ((name, m) in BridgeShapes.methods) {
                    put(name, JsonArray(listOf(JsonArray(m.args.map { JsonPrimitive(it) }), JsonArray(m.required.map { JsonPrimitive(it) }))))
                }
            }.toString()
        }
    }
}
