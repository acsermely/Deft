package app.barebone.bridge

import android.webkit.ConsoleMessage
import app.barebone.data.InstalledWebApp

/**
 * The errors and warnings of the agent-made apps, kept in memory for `develop.logs`: the page's console errors and
 * warnings, renderer deaths, and failed or refused bridge calls. Nothing is written to disk, and it starts empty
 * each time the launcher starts.
 *
 * One app keeps its last [perApp] entries. A line repeated right after itself is one entry with a count (" (×N)").
 * At most [maxApps] apps are held; the one used longest ago is dropped first.
 */
class DevelopLogBuffer(
    private val perApp: Int = PER_APP,
    private val maxApps: Int = MAX_APPS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** One entry as `develop.logs` returns it. [message] already carries the repeat count. */
    data class Entry(
        val at: Long,
        val level: String,
        val source: String,
        val message: String,
        val url: String?,
        val line: Int?,
    )

    /** What [read] returns. [truncated] is true when an entry newer than the `since` asked for was dropped from the ring. */
    class Read(val entries: List<Entry>, val truncated: Boolean)

    private class Stored(
        var at: Long,
        val level: String,
        val source: String,
        val message: String,
        val url: String?,
        val line: Int?,
        var count: Int,
    )

    private class Ring {
        val entries = ArrayDeque<Stored>()
        /** The time of the newest entry ever dropped from this ring, or null when none was. */
        var droppedAt: Long? = null
    }

    private val lock = Any()

    // Access order, so the first key is the app used longest ago.
    private val apps = LinkedHashMap<String, Ring>(16, 0.75f, true)

    /** Adds one entry for [appId]. [message] is cut to [MESSAGE_MAX] characters. */
    fun add(appId: String, level: String, source: String, message: String, url: String?, line: Int?) {
        val cut = message.take(MESSAGE_MAX)
        val now = clock()
        synchronized(lock) {
            val ring = apps[appId] ?: Ring().also {
                if (apps.size >= maxApps) apps.remove(apps.keys.first())
                apps[appId] = it
            }
            val last = ring.entries.lastOrNull()
            if (last != null && last.level == level && last.source == source && last.message == cut &&
                last.url == url && last.line == line
            ) {
                last.count++
                last.at = now
                return
            }
            if (ring.entries.size >= perApp) {
                val dropped = ring.entries.removeFirst()
                ring.droppedAt = maxOf(ring.droppedAt ?: dropped.at, dropped.at)
            }
            ring.entries.addLast(Stored(now, level, source, cut, url, line, 1))
        }
    }

    /** The entries of [appId] with `at` after [since] (all of them when [since] is null), oldest first. */
    fun read(appId: String, since: Long?): Read = synchronized(lock) {
        val ring = apps[appId] ?: return Read(emptyList(), false)
        val entries = ring.entries
            .filter { since == null || it.at > since }
            .map { s ->
                Entry(
                    at = s.at,
                    level = s.level,
                    source = s.source,
                    message = if (s.count > 1) "${s.message} (×${s.count})" else s.message,
                    url = s.url,
                    line = s.line,
                )
            }
        val dropped = ring.droppedAt
        Read(entries, dropped != null && dropped > (since ?: Long.MIN_VALUE))
    }

    /** Forgets [appId]'s entries (a new version was applied, or the app was removed). */
    fun clear(appId: String) {
        synchronized(lock) { apps.remove(appId) }
    }

    companion object {
        const val PER_APP = 200
        const val MAX_APPS = 32
        const val MESSAGE_MAX = 600
    }
}

/** The launcher's one buffer, read by `develop.logs` and filled by the WebViews of agent-made apps. */
object DevelopLogs {
    val buffer = DevelopLogBuffer()

    /**
     * Records one line of [app]'s page, or of its run, when [app] is an agent-made app. Installed websites are never
     * recorded: their console may hold private data. [url] is shown relative to the app's own origin.
     */
    fun record(app: InstalledWebApp, level: String, source: String, message: String, url: String? = null, line: Int? = null) {
        if (app.workspaceSlug == null) return
        buffer.add(app.id, level, source, message, localUrl(url, app.origin), line?.takeIf { it > 0 })
    }

    /** A line [app]'s page logged. Only errors and warnings are kept; the page's own uncaught errors arrive here too. */
    fun console(app: InstalledWebApp, m: ConsoleMessage) {
        val level = when (m.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR -> "error"
            ConsoleMessage.MessageLevel.WARNING -> "warn"
            else -> return
        }
        record(app, level, "console", m.message().orEmpty(), m.sourceId(), m.lineNumber())
    }

    /**
     * [app]'s renderer went away. Only a crash is recorded: the system reclaiming an off-screen page is normal. The
     * renderer is shared by every WebView, so the message says that another app may be the cause.
     */
    fun renderGone(app: InstalledWebApp, crashed: Boolean) {
        if (!crashed) return
        record(app, level = "error", source = "crash", message = "the page's process crashed (apps share it, so another open app may be the cause)")
    }

    /** A bridge call of [app] that failed or was refused. [method] is the call; no arguments and no payload go in. */
    fun bridgeFailure(app: InstalledWebApp, method: String, code: String, message: String) {
        val text = if (message.isBlank()) "$method: $code" else "$method: $code $message"
        record(app, level = if (code == BridgeErrors.FAILED) "error" else "warn", source = "bridge", message = text)
    }

    /** Forgets everything recorded for the app row [webAppId]. */
    fun clear(webAppId: String) {
        buffer.clear(webAppId)
    }

    /** [url] without the app's own origin, so `https://<id>.app.barebone.internal/main.js` reads `main.js`. Other origins stay whole. */
    fun localUrl(url: String?, origin: String): String? {
        if (url.isNullOrEmpty()) return null
        val base = origin.trimEnd('/')
        return when {
            url.equals(base, ignoreCase = true) || url.equals("$base/", ignoreCase = true) -> "/"
            url.startsWith("$base/", ignoreCase = true) -> url.substring(base.length + 1)
            else -> url
        }
    }
}
