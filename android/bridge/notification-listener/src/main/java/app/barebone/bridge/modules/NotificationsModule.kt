package app.barebone.bridge.modules

import app.barebone.bridge.HostRuntime
import android.content.Context
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.HostSurfaces
import app.barebone.bridge.NotificationsSpec
import app.barebone.notifications.BareboneNotificationListener
import app.barebone.notifications.BareboneNotificationListener.ActResult
import app.barebone.special.SystemAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray

// DEVICE-UNCHECKED (notification listener): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an app granted android.notifications.listen sees, opens, clears and replies to other apps' notifications, and only the holder gets events.
// Remove this note once checked.
/**
 * `notifications.*` (SPECIAL exclusive `android.notifications.listen`): read, dismiss, reply
 * to and open other apps' notifications through [BareboneNotificationListener]. Only the holder of
 * group `notif-listener` gets here (the grant check in `BridgeService.invoke`; checked again).
 * The launcher's own notifications are invisible to every method. `open` needs the app on
 * screen; the others also work in background runs.
 */
class NotificationsModule(private val context: Context) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = withContext(Dispatchers.IO) {
        val holder = HostRuntime.repository.specialHolder(NotificationsSpec.GROUP)
        if (holder != request.webAppId) {
            return@withContext BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "android.notifications.listen is revoked")
        }
        if (!SystemAccess.NOTIFICATION_LISTENER.isGranted(context)) {
            return@withContext BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "Notification access")
        }
        val listener = BareboneNotificationListener.instance
        if (listener == null) {
            BareboneNotificationListener.rebind(context)
            return@withContext BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Notification access is starting; try again in a moment")
        }
        when (request.method) {
            "android.notifications.active" -> {
                val rows = listener.activeShaped()
                BridgeOutcome.Ok(JsonArray(rows), metadata = """{"count":${rows.size}}""")
            }
            "android.notifications.dismiss" -> withKey(request) { key ->
                if (listener.dismiss(key)) BridgeOutcome.Ok() else noSuch()
            }
            "android.notifications.reply" -> when (val r = NotificationsSpec.parseReply(request.args)) {
                is NotificationsSpec.Parsed.Bad -> BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, r.message)
                is NotificationsSpec.Parsed.Ok -> outcome(listener.reply(r.value.key, r.value.actionIndex, r.value.text))
            }
            "android.notifications.open" -> {
                if (HostSurfaces.forRequest(request) == null) {
                    return@withContext BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
                }
                withKey(request) { key -> outcome(listener.open(key)) }
            }
            else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    private inline fun withKey(request: BridgeRequest, block: (String) -> BridgeOutcome): BridgeOutcome =
        when (val k = NotificationsSpec.parseKey(request.args)) {
            is NotificationsSpec.Parsed.Bad -> BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, k.message)
            is NotificationsSpec.Parsed.Ok -> block(k.value)
        }

    private fun noSuch() = BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "no such notification")

    private fun outcome(r: ActResult): BridgeOutcome = when (r) {
        ActResult.OK -> BridgeOutcome.Ok()
        ActResult.NO_SUCH -> noSuch()
        ActResult.NO_ACTION -> BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "no such action")
        ActResult.NOT_REPLY -> BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "that action takes no reply")
        ActResult.GONE -> BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "The other app no longer accepts this")
    }
}
