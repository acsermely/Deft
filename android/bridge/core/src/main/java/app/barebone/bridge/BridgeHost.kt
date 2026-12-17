package app.barebone.bridge

import android.app.Service
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope

/** Where a bridge call's events go: one open page of one web app. */
interface BridgeEventSink {
    val webAppId: String

    fun dispatchEvent(event: String, payloadJson: String)
}

/**
 * The launcher's bridge service as bridge modules see it: a [Service] (so it is a Context for system services,
 * resources and content resolvers) that also delivers events to open pages and starts background runs. The launcher's
 * BridgeService extends it; modules take it in their constructor and never depend on the launcher itself.
 */
abstract class BridgeHost : Service() {
    abstract val repository: HostRepository

    /** A scope that lives as long as the service. */
    abstract val hostScope: CoroutineScope

    /** True when the app has a page bridge connected right now (a window, preview, background run or service page). */
    abstract fun isLive(webAppId: String): Boolean

    /** True when the app has any bridge connected (today the same set as [isLive]; modules use it for sockets and discovery). */
    abstract fun hasSink(webAppId: String): Boolean

    /** Delivers [event] to the app's open pages, or queues it for the next open. */
    abstract suspend fun emit(webAppId: String, event: String, payloadJson: String)

    /** Like [emit], but only to an open page; never queued. False when no page is open. */
    abstract suspend fun emitLive(webAppId: String, event: String, payloadJson: String): Boolean

    /** Hands trigger [name] to the background runner of every app that declares it and holds `background`. */
    abstract fun wakeBackground(name: String, payloadJson: String, only: String? = null)

    /** A background run says it has finished (`background.done`), so its page closes early. */
    abstract fun backgroundDone(webAppId: String)

    /** The module registered for method prefix [prefix] (the first one), or null. */
    abstract fun module(prefix: String): BridgeModule?

    companion object {
        @Volatile
        private var current: BridgeHost? = null

        @Volatile
        private var launcher: HostLauncher? = null

        /** The running service, or null when it is not up. */
        fun instanceOrNull(): BridgeHost? = current

        fun setCurrent(host: BridgeHost?) {
            current = host
        }

        /** Set once by the launcher: how to start the service and how to wake a background run. */
        fun install(hooks: HostLauncher) {
            launcher = hooks
        }

        /** Starts the bridge service (no-op before [install]). */
        fun start(context: Context) {
            launcher?.startService(context)
        }

        /**
         * Wakes the service if needed and hands trigger [name] to the background runner for [webAppId]. False when
         * Android refused to start the service.
         */
        fun backgroundTrigger(context: Context, webAppId: String, name: String, payloadJson: String = "{}"): Boolean =
            launcher?.backgroundTrigger(context, webAppId, name, payloadJson) ?: false

        /** An intent that starts the bridge service; modules add an action that their provider's handleServiceIntent takes. */
        fun serviceIntent(context: Context): Intent? = launcher?.serviceIntent(context)
    }
}

/** What the launcher gives the bridge modules that run outside the service (receivers, tiles, listeners). */
interface HostLauncher {
    fun startService(context: Context)
    fun backgroundTrigger(context: Context, webAppId: String, name: String, payloadJson: String): Boolean
    fun serviceIntent(context: Context): Intent
}
