package app.deft.bridge

import android.content.Context
import android.content.Intent
import app.deft.background.BackgroundTriggers
import app.deft.catalog.Capability
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Full build: incoming SMS and MMS, compose requests (a "send to" link or a quick reply) and call events.
 * The receivers and telephony services start BridgeService (a foreground service in this build) with one of
 * these actions; [handle] turns it into an event for the SMS or calls holder, a notification and a
 * background run.
 */
object FullBridgeEvents {
    const val ACTION_INCOMING_SMS = "app.deft.INCOMING_SMS"
    const val ACTION_INCOMING_MMS = "app.deft.INCOMING_MMS"
    const val ACTION_COMPOSE = "app.deft.SMS_COMPOSE"
    const val ACTION_TELEPHONY_EVENT = "app.deft.TELEPHONY_EVENT"
    const val EXTRA_FROM = "from"
    const val EXTRA_TO = "to"
    const val EXTRA_BODY = "body"
    const val EXTRA_SUBJECT = "subject"
    const val EXTRA_TELEPHONY_EVENT = "telephonyEvent"
    const val EXTRA_TELEPHONY_PAYLOAD = "telephonyPayload"

    fun incomingSms(context: Context, from: String, body: String) = start(context, ACTION_INCOMING_SMS) {
        putExtra(EXTRA_FROM, from)
        putExtra(EXTRA_BODY, body)
    }

    fun incomingMms(context: Context, from: String, subject: String) = start(context, ACTION_INCOMING_MMS) {
        putExtra(EXTRA_FROM, from)
        putExtra(EXTRA_SUBJECT, subject)
    }

    fun telephonyEvent(context: Context, event: String, payloadJson: String) = start(context, ACTION_TELEPHONY_EVENT) {
        putExtra(EXTRA_TELEPHONY_EVENT, event)
        putExtra(EXTRA_TELEPHONY_PAYLOAD, payloadJson)
    }

    fun compose(context: Context, to: String, body: String) = start(context, ACTION_COMPOSE) {
        putExtra(EXTRA_TO, to)
        putExtra(EXTRA_BODY, body)
    }

    private fun start(context: Context, action: String, extras: Intent.() -> Unit) {
        val i = Intent(context, BridgeService::class.java).apply {
            this.action = action
            extras()
        }
        // SMS_DELIVER, WAP_PUSH_DELIVER and the in-call / respond-via-message services may start a
        // foreground service from the background.
        context.startForegroundService(i)
    }

    /** From BridgeService.onStartCommand; false when [intent] is not one of these actions. */
    suspend fun handle(service: BridgeService, intent: Intent): Boolean {
        when (intent.action) {
            ACTION_INCOMING_SMS -> incomingSms(service, intent)
            ACTION_INCOMING_MMS -> incomingMms(service, intent)
            ACTION_COMPOSE -> compose(service, intent)
            ACTION_TELEPHONY_EVENT -> telephonyEvent(service, intent)
            else -> return false
        }
        return true
    }

    private suspend fun incomingSms(service: BridgeService, intent: Intent) {
        val repository = service.repository
        val from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        val holder = repository.smsHolderId()
        repository.log(
            webAppId = holder,
            source = "inbound",
            capability = Capability.SMS_READ.id,
            method = "sms.received",
            outcome = if (holder == null) "webAppId=none" else "ok",
        )
        val payload = buildJsonObject {
            put("from", JsonPrimitive(from))
            put("body", JsonPrimitive(body))
            put("timestamp", JsonPrimitive(System.currentTimeMillis()))
        }.toString()
        if (holder != null) {
            service.emit(holder, "sms.received", payload)
            SmsNotifications.notify(service, holder, from)
            service.wakeBackground(BackgroundTriggers.SMS, payload, only = holder)
        }
    }

    private suspend fun incomingMms(service: BridgeService, intent: Intent) {
        val repository = service.repository
        val from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        val subject = intent.getStringExtra(EXTRA_SUBJECT).orEmpty()
        val holder = repository.smsHolderId()
        repository.log(
            webAppId = holder,
            source = "inbound",
            capability = Capability.SMS_READ.id,
            method = "sms.mmsReceived",
            outcome = if (holder == null) "webAppId=none" else "ok",
        )
        val payload = buildJsonObject {
            put("from", JsonPrimitive(from))
            put("subject", JsonPrimitive(subject))
            put("timestamp", JsonPrimitive(System.currentTimeMillis()))
        }.toString()
        if (holder != null) {
            service.emit(holder, "sms.mmsReceived", payload)
            SmsNotifications.notifyMms(service, holder, from)
            service.wakeBackground(BackgroundTriggers.SMS, payload, only = holder)
        }
    }

    private suspend fun telephonyEvent(service: BridgeService, intent: Intent) {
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
            if (event == "telephony.incoming") {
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

    private suspend fun compose(service: BridgeService, intent: Intent) {
        val holder = service.repository.smsHolderId() ?: return
        val to = intent.getStringExtra(EXTRA_TO).orEmpty()
        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        val payload = buildJsonObject {
            put("to", JsonPrimitive(to))
            put("body", JsonPrimitive(body))
        }.toString()
        service.emit(holder, "sms.composeRequested", payload)
    }
}
