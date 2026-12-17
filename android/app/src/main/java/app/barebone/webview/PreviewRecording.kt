package app.barebone.webview

import app.barebone.bridge.BridgeTap
import app.barebone.util.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale

/**
 * What the app did with the real bridge during one agent `apps.preview` run, in two forms. [format] is the short
 * summary for the tool result: calls with their outcome, subscriptions, events (count, and per index of a numeric
 * `values` array the range or the few distinct values) and console errors/warnings. [trace] is everything, in order
 * and with timestamps: each call with its arguments and result, each event with its payload, and console lines of
 * every level. The agent gets the summary and greps the trace from a scratch file, so a bug that only shows in a
 * payload or a `console.log` line needs no second run. Binary (`{"$bytes": …}`) fields are also shown as hex. The text is
 * device and app data (untrusted).
 */
class PreviewRecording(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) : BridgeTap {
    private val lock = Any()
    private val start = clock()
    private val trace = StringBuilder()
    private var traceLines = 0
    private var dropped = 0
    private var logs = 0
    private val calls = LinkedHashMap<String, Int>()
    private val pending = HashMap<String, Int>()
    private val subs = LinkedHashMap<String, Int>()
    private val events = LinkedHashMap<String, EventStats>()
    private val console = ArrayList<String>()
    private var errors = 0
    private var warnings = 0

    private class EventStats {
        var count = 0
        val indexes = ArrayList<IndexStats>()
    }

    private class IndexStats {
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        var distinct: LinkedHashSet<Double>? = LinkedHashSet()

        fun add(v: Double) {
            if (v < min) min = v
            if (v > max) max = v
            val d = distinct ?: return
            d.add(v)
            if (d.size > MAX_DISTINCT) distinct = null
        }
    }

    override fun call(method: String, argsJson: String) {
        synchronized(lock) {
            bump(pending, method.take(64))
            line("CALL", "${method.take(64)} ${argsJson.take(MAX_PAYLOAD)}", argsJson)
        }
    }

    override fun result(method: String, ok: Boolean, code: String?, valueJson: String?, message: String?) {
        val m = method.take(64)
        synchronized(lock) {
            pending[m]?.let { if (it <= 1) pending.remove(m) else pending[m] = it - 1 }
            bump(calls, if (ok) "$m ok" else "$m error ${code.orEmpty().take(32)}")
            if (ok) {
                line("OK", "$m ${valueJson?.take(MAX_PAYLOAD) ?: "null"}", valueJson)
            } else {
                line("ERR", "$m ${code.orEmpty().take(32)} ${message.orEmpty().take(500)}", null)
            }
        }
    }

    override fun subscribe(event: String) {
        synchronized(lock) {
            bump(subs, event.take(64))
            line("SUB", event.take(64), null)
        }
    }

    override fun event(event: String, payloadJson: String) {
        val values = numericValues(payloadJson)
        synchronized(lock) {
            line("EVENT", "${event.take(64)} ${payloadJson.take(MAX_PAYLOAD)}", payloadJson)
            val stats = events[event.take(64)] ?: if (events.size < MAX_KEYS) EventStats().also { events[event.take(64)] = it } else return
            stats.count++
            values?.forEachIndexed { i, v ->
                if (i >= MAX_INDEXES) return@forEachIndexed
                while (stats.indexes.size <= i) stats.indexes.add(IndexStats())
                if (v != null) stats.indexes[i].add(v)
            }
        }
    }

    /**
     * One console line of the page: [level] ERROR, WARN, LOG, INFO or DEBUG (uncaught errors arrive as `[uncaught] …`
     * errors). Every line goes to the trace; errors and warnings also to the summary.
     */
    fun console(level: String, text: String) {
        synchronized(lock) {
            line("CONSOLE", "$level ${text.take(MAX_PAYLOAD).replace("\n", "\n    ")}", null)
            when (level) {
                "ERROR" -> errors++
                "WARN" -> warnings++
                else -> { logs++; return }
            }
            if (console.size < MAX_CONSOLE) console.add("$level ${WebViewFindings.clip(text).take(200)}")
        }
    }

    /** The whole run, one line per call, result, subscription, event and console line (see the class comment). */
    fun trace(): String = synchronized(lock) {
        if (dropped == 0) trace.toString() else "$trace… $dropped more lines dropped: the recording is capped at ${MAX_TRACE / 1024 / 1024} MB\n"
    }

    /** Lines in [trace]. */
    fun traceLines(): Int = synchronized(lock) { traceLines }

    private fun line(kind: String, body: String, json: String?) {
        if (trace.length > MAX_TRACE) { dropped++; return }
        val ms = clock() - start
        trace.append('+').append(String.format(Locale.ROOT, "%.3f", ms / 1000.0)).append("s ").append(kind).append(' ').append(body).append('\n')
        traceLines++
        val hex = json?.let { hexOfBase64(it) } ?: return
        trace.append("    hex ").append(hex).append('\n')
        traceLines++
    }

    /** The recording section of the report, at most [MAX_TEXT] characters. */
    fun format(): String = synchronized(lock) {
        val out = StringBuilder()
        out.append("bridge calls: ")
        val callItems = calls.map { (k, n) -> if (n > 1) "$k ×$n" else k } + pending.map { (m, n) -> if (n > 1) "$m pending ×$n" else "$m pending" }
        out.append(if (callItems.isEmpty()) "none" else callItems.joinToString(", "))
        out.append("\nsubscriptions: ")
        out.append(if (subs.isEmpty()) "none" else subs.entries.joinToString(", ") { (k, n) -> if (n > 1) "$k ×$n" else k })
        out.append("\nevents: ")
        if (events.isEmpty()) out.append("none")
        out.append(
            events.entries.joinToString("; ") { (name, s) ->
                val idx = s.indexes.mapIndexedNotNull { i, x ->
                    if (x.min > x.max) return@mapIndexedNotNull null
                    val d = x.distinct
                    if (d != null) "[$i] {${d.joinToString(",") { num(it) }}}" else "[$i] ${num(x.min)}..${num(x.max)}"
                }
                "$name ×${s.count}" + if (idx.isEmpty()) "" else " values " + idx.joinToString(" ")
            },
        )
        out.append("\nconsole: ")
        if (errors == 0 && warnings == 0) {
            out.append("no errors or warnings")
        } else {
            out.append(errors).append(" errors, ").append(warnings).append(" warnings")
            console.forEach { out.append('\n').append(it) }
            val more = errors + warnings - console.size
            if (more > 0) out.append("\n… +").append(more).append(" more in the recording")
        }
        if (logs > 0) out.append("\nother console lines: ").append(logs).append(" (in the recording)")
        val text = out.toString()
        if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT - 1) + "…"
    }

    private fun bump(map: MutableMap<String, Int>, key: String) {
        val now = map[key]
        if (now == null && map.size >= MAX_KEYS) return
        map[key] = (now ?: 0) + 1
    }

    companion object {
        const val MAX_TEXT = 4 * 1024
        private const val MAX_DISTINCT = 8
        private const val MAX_INDEXES = 8
        private const val MAX_KEYS = 40
        private const val MAX_CONSOLE = 12

        /** One payload, argument list or console line in the trace. */
        private const val MAX_PAYLOAD = 64 * 1024

        /** The whole trace; a run past it keeps its start and counts the rest. */
        const val MAX_TRACE = 4 * 1024 * 1024

        /** Decoded bytes shown as hex per bytes field. */
        private const val MAX_HEX_BYTES = 4096
        private val BASE64_FIELD = Regex("\"\\\$bytes\"\\s*:\\s*\"([A-Za-z0-9+/=_-]{4,})\"")
        private val json = Json { ignoreUnknownKeys = true }

        /** The first bytes field (`{"$bytes": base64}`) of [json] decoded and shown as hex (cut at [MAX_HEX_BYTES]); null when none. */
        internal fun hexOfBase64(json: String): String? {
            val b64 = BASE64_FIELD.find(json)?.groupValues?.get(1) ?: return null
            val bytes = runCatching { java.util.Base64.getDecoder().decode(b64) }
                .recoverCatching { java.util.Base64.getUrlDecoder().decode(b64) }.getOrNull() ?: return null
            val shown = bytes.take(MAX_HEX_BYTES).toByteArray().toHex()
            return if (bytes.size > MAX_HEX_BYTES) "$shown… (${bytes.size} bytes)" else shown
        }

        /** The `values` array of an event payload as numbers (null entries for non-numbers); null when there is none. */
        internal fun numericValues(payloadJson: String): List<Double?>? {
            if (!payloadJson.contains("\"values\"")) return null
            val obj = runCatching { json.parseToJsonElement(payloadJson) as? JsonObject }.getOrNull() ?: return null
            val arr = obj["values"] as? JsonArray ?: return null
            return arr.map { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull?.takeIf { d -> d.isFinite() } }
        }

        /** Short number: whole numbers as is, others with up to 3 decimals. */
        internal fun num(v: Double): String {
            if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) return v.toLong().toString()
            return String.format(Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }
        }
    }
}
