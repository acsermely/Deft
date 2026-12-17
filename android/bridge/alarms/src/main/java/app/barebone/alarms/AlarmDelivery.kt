package app.barebone.alarms

import app.barebone.bridge.BridgeHost
import app.barebone.bridge.HostRuntime
import android.content.Context
import app.barebone.background.BackgroundTriggers
import app.barebone.background.BackgroundWake
import app.barebone.bridge.OriginNotifications
import app.barebone.catalog.Capability
import app.barebone.data.AlarmEntity
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * What a fired alarm becomes, whoever runs it: the `alarms.fired` event and the notification
 * the alarm carries. Receivers call [deliver] in-process (no service start, which Android refuses
 * from the background); a running [BridgeHost] only changes how the event is emitted.
 * No app JS runs here: the notification is the alarm's own title and body, and the event
 * waits in the pending queue until the app is open.
 */
object AlarmDelivery {
    const val EVENT = "alarms.fired"

    class Fired(val payloadJson: String, val title: String, val body: String, val url: String?)

    /** Pure: the event payload and notification content for [alarm]. */
    fun plan(alarm: AlarmEntity): Fired = Fired(
        payloadJson = buildJsonObject {
            put("id", JsonPrimitive(alarm.id))
            put("title", JsonPrimitive(alarm.title))
            put("body", JsonPrimitive(alarm.body))
            if (alarm.url != null) put("url", JsonPrimitive(alarm.url))
            put("triggerAt", JsonPrimitive(alarm.triggerAt))
        }.toString(),
        title = alarm.title,
        body = alarm.body,
        url = alarm.url,
    )

    /** Fires [alarmId] of [webAppId]: event, notification, background wake, audit row, then the alarm is spent. */
    suspend fun deliver(context: Context, webAppId: String, alarmId: String) {
        if (webAppId.isBlank() || alarmId.isBlank()) return
        val repository = HostRuntime.repository
        val alarm = repository.getAlarm(alarmId) ?: return
        if (alarm.webAppId != webAppId) return
        val fired = plan(alarm)
        val service = BridgeHost.instanceOrNull()
        if (service != null) service.emit(webAppId, EVENT, fired.payloadJson)
        else repository.enqueueEvent(webAppId, EVENT, fired.payloadJson)
        OriginNotifications.post(context, webAppId, repository.getApp(webAppId)?.name.orEmpty(), fired.title, fired.body, fired.url)
        BackgroundWake.wake(context.applicationContext, BackgroundTriggers.ALARMS, fired.payloadJson, only = webAppId)
        repository.log(
            webAppId = webAppId,
            source = "inbound",
            capability = Capability.ALARMS.id,
            method = EVENT,
            outcome = "ok",
        )
        repository.deleteAlarm(alarmId)
        AlarmScheduler.cancel(context, alarmId)
    }
}
