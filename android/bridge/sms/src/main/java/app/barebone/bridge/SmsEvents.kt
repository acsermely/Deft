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
 * Incoming SMS and MMS and compose requests (a "send to" link or a quick reply). The receivers and services start
 * the bridge service (a foreground service in this build) with one of these actions; [handle] (from the `sms`
 * provider) turns it into an event for the SMS holder, a notification and a background run.
 */
object SmsEvents {
    const val ACTION_INCOMING_SMS = "app.barebone.INCOMING_SMS"
    const val ACTION_INCOMING_MMS = "app.barebone.INCOMING_MMS"
    const val ACTION_COMPOSE = "app.barebone.SMS_COMPOSE"
    const val EXTRA_FROM = "from"
    const val EXTRA_TO = "to"
    const val EXTRA_BODY = "body"
    const val EXTRA_SUBJECT = "subject"

    fun incomingSms(context: Context, from: String, body: String) = start(context, ACTION_INCOMING_SMS) {
        putExtra(EXTRA_FROM, from)
        putExtra(EXTRA_BODY, body)
    }

    fun incomingMms(context: Context, from: String, subject: String) = start(context, ACTION_INCOMING_MMS) {
        putExtra(EXTRA_FROM, from)
        putExtra(EXTRA_SUBJECT, subject)
    }

    fun compose(context: Context, to: String, body: String) = start(context, ACTION_COMPOSE) {
        putExtra(EXTRA_TO, to)
        putExtra(EXTRA_BODY, body)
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

    /** From the bridge service's start; false when [intent] is not one of these actions. */
    suspend fun handle(service: BridgeHost, intent: Intent): Boolean {
        when (intent.action) {
            ACTION_INCOMING_SMS -> incomingSms(service, intent)
            ACTION_INCOMING_MMS -> incomingMms(service, intent)
            ACTION_COMPOSE -> compose(service, intent)
            else -> return false
        }
        return true
    }

    private suspend fun incomingSms(service: BridgeHost, intent: Intent) {
        val repository = service.repository
        val from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        val holder = repository.smsHolderId()
        repository.log(
            webAppId = holder,
            source = "inbound",
            capability = Capability.SMS_READ.id,
            method = "android.sms.received",
            outcome = if (holder == null) "webAppId=none" else "ok",
        )
        val payload = buildJsonObject {
            put("from", JsonPrimitive(from))
            put("body", JsonPrimitive(body))
            put("timestamp", JsonPrimitive(System.currentTimeMillis()))
        }.toString()
        if (holder != null) {
            service.emit(holder, "android.sms.received", payload)
            SmsNotifications.notify(service, holder, from)
            service.wakeBackground(BackgroundTriggers.SMS, payload, only = holder)
        }
    }

    private suspend fun incomingMms(service: BridgeHost, intent: Intent) {
        val repository = service.repository
        val from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        val subject = intent.getStringExtra(EXTRA_SUBJECT).orEmpty()
        val holder = repository.smsHolderId()
        repository.log(
            webAppId = holder,
            source = "inbound",
            capability = Capability.SMS_READ.id,
            method = "android.sms.mmsReceived",
            outcome = if (holder == null) "webAppId=none" else "ok",
        )
        val payload = buildJsonObject {
            put("from", JsonPrimitive(from))
            put("subject", JsonPrimitive(subject))
            put("timestamp", JsonPrimitive(System.currentTimeMillis()))
        }.toString()
        if (holder != null) {
            service.emit(holder, "android.sms.mmsReceived", payload)
            SmsNotifications.notifyMms(service, holder, from)
            service.wakeBackground(BackgroundTriggers.SMS, payload, only = holder)
        }
    }

    private suspend fun compose(service: BridgeHost, intent: Intent) {
        val holder = service.repository.smsHolderId() ?: return
        val to = intent.getStringExtra(EXTRA_TO).orEmpty()
        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        val payload = buildJsonObject {
            put("to", JsonPrimitive(to))
            put("body", JsonPrimitive(body))
        }.toString()
        service.emit(holder, "android.sms.composeRequested", payload)
    }
}
