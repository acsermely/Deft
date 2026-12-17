package app.barebone.push

import app.barebone.bridge.BridgeHost
import app.barebone.bridge.HostRuntime
import android.content.Context
import android.util.Log
import app.barebone.background.BackgroundTriggers
import app.barebone.background.BackgroundWake
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.NotifySpec
import app.barebone.bridge.OriginNotifications
import app.barebone.bridge.PushSpec
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted

// DEVICE-UNCHECKED (UnifiedPush): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an ntfy-backed sample receives a push with the app closed.
// Remove this note once checked.
/**
 * Hands a push message to its app, following [PushSpec.route]. Each message is an
 * audit row `push.message` with the route and the size in bytes; never the contents.
 */
object PushDelivery {
    private const val TAG = "PushDelivery"

    suspend fun deliver(context: Context, webAppId: String, bytes: ByteArray) {
        val repository = HostRuntime.repository
        val app = repository.getApp(webAppId)
        if (app == null) {
            PushRegistry.unregister(context, webAppId)
            return
        }
        if (Capability.PUSH !in app.requiredCapabilities || !repository.grantLevel(webAppId, Capability.PUSH).isGranted()) {
            PushRegistry.unregister(context, webAppId)
            audit(webAppId, BridgeErrors.NOT_GRANTED, bytes.size)
            return
        }
        if (PushSpec.tooLarge(bytes)) {
            audit(webAppId, OUTCOME_TOO_LARGE, bytes.size)
            return
        }
        val service = BridgeHost.instanceOrNull()
        val live = service?.isLive(webAppId) == true
        val wants = BackgroundTriggers.wants(BackgroundWake.candidate(repository, app), BackgroundTriggers.PUSH)
        val notification = PushSpec.notification(bytes)
        val route = PushSpec.route(live, wants, notification != null)
        val payload = PushSpec.payload(bytes)
        // Live: straight to the page. Otherwise the event waits for the next open in every case.
        if (service != null) service.emit(webAppId, PushSpec.EVENT_MESSAGE, payload)
        else repository.enqueueEvent(webAppId, PushSpec.EVENT_MESSAGE, payload)
        var outcome = route.name.lowercase()
        when (route) {
            PushSpec.Route.TRIGGER -> {
                val started = BridgeHost.backgroundTrigger(context, webAppId, BackgroundTriggers.PUSH, payload)
                // Android may refuse to wake a closed launcher; show the notification the message asks for.
                if (!started && notification != null) {
                    post(context, webAppId, app.name, notification)
                    outcome = "trigger_blocked_notify"
                }
            }
            PushSpec.Route.NOTIFY -> post(context, webAppId, app.name, notification!!)
            PushSpec.Route.EVENT, PushSpec.Route.QUEUE -> Unit
        }
        audit(webAppId, outcome, bytes.size)
    }

    /** `push.endpointChanged` / `push.unregistered` for an app that still holds `push`. */
    suspend fun notifyApp(webAppId: String, event: String, payloadJson: String) {
        val repository = HostRuntime.repository
        repository.getApp(webAppId) ?: return
        if (!repository.grantLevel(webAppId, Capability.PUSH).isGranted()) return
        val service = BridgeHost.instanceOrNull()
        if (service != null) service.emit(webAppId, event, payloadJson)
        else repository.enqueueEvent(webAppId, event, payloadJson)
    }

    private fun post(context: Context, webAppId: String, appName: String, n: PushSpec.Notification) {
        val spec = NotifySpec.Post(
            id = "push-${System.currentTimeMillis()}",
            channel = NotifySpec.DEFAULT_CHANNEL,
            title = n.title,
            body = n.body,
            url = null,
            actions = emptyList(),
            reply = null,
            progress = null,
            ongoing = false,
            silent = false,
            group = null,
            imageBase64 = null,
        )
        try {
            OriginNotifications.post(context, webAppId, appName, spec)
        } catch (e: Exception) {
            Log.w(TAG, "push notification not shown: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun audit(webAppId: String, outcome: String, size: Int) {
        HostRuntime.repository.log(
            webAppId, "inbound", Capability.PUSH.id, PushSpec.EVENT_MESSAGE, outcome, "{\"bytes\":$size}",
        )
    }

    const val OUTCOME_TOO_LARGE = "too_large"
}
