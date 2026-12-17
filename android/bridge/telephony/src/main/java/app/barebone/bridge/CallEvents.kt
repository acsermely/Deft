package app.barebone.bridge

import android.content.Context
import android.content.Intent
import app.barebone.background.BackgroundTriggers
import app.barebone.catalog.Capability
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Call events. The in-call service starts the bridge service (a foreground service in this build) with
 * [ACTION_TELEPHONY_EVENT]; [handle] (from the `telephony` provider) turns it into an event for the calls holder,
 * a notification and a background run.
 */
object CallEvents {
    const val ACTION_TELEPHONY_EVENT = "app.barebone.TELEPHONY_EVENT"
    const val EXTRA_TELEPHONY_EVENT = "telephonyEvent"
    const val EXTRA_TELEPHONY_PAYLOAD = "telephonyPayload"

    fun telephonyEvent(context: Context, event: String, payloadJson: String) = start(context, ACTION_TELEPHONY_EVENT) {
        putExtra(EXTRA_TELEPHONY_EVENT, event)
        putExtra(EXTRA_TELEPHONY_PAYLOAD, payloadJson)
    }

    private fun start(context: Context, action: String, extras: Intent.() -> Unit) {
        val i = (BridgeHost.serviceIntent(context) ?: return).apply {
            this.action = action
            extras()
        }
        // SMS_DELIVER, WAP_PUSH_DELIVER and the in-call / respond-via-message services may start a
        // foreground service from the background.
        context.startForegroundService(i)
    }

    /** From the bridge service's start; false when [intent] is not a call event. */
    suspend fun handle(service: BridgeHost, intent: Intent): Boolean {
        if (intent.action != ACTION_TELEPHONY_EVENT) return false
        telephonyEvent(service, intent)
        return true
    }

    private suspend fun telephonyEvent(service: BridgeHost, intent: Intent) {
        val repository = service.repository
        val event = intent.getStringExtra(EXTRA_TELEPHONY_EVENT).orEmpty()
        val payload = intent.getStringExtra(EXTRA_TELEPHONY_PAYLOAD).orEmpty()
        val holder = repository.telephonyHolderId()
        repository.log(
            webAppId = holder,
            source = "inbound",
            capability = Capability.CALLS_CONTROL.id,
            method = event,
            outcome = if (holder == null) "webAppId=none" else "ok",
        )
        if (holder != null) {
            service.emit(holder, event, payload.ifBlank { "{}" })
            if (event == "android.calls.incoming") {
                val from = runCatching {
                    BridgeJson.parseToJsonElement(payload).jsonObject["handle"]?.jsonPrimitive?.content
                }.getOrNull().orEmpty()
                OriginNotifications.post(
                    service,
                    holder,
                    repository.getApp(holder)?.name.orEmpty(),
                    "Incoming call",
                    if (from.isBlank()) "Open the phone web app" else "From $from",
                )
                service.wakeBackground(BackgroundTriggers.CALLS, payload.ifBlank { "{}" }, only = holder)
            }
        }
    }
}
