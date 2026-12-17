package app.barebone.bridge.calendar

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.CalendarCatalog
import app.barebone.bridge.modules.CalendarModule

/** The `calendar` bridge module group. */
class CalendarProvider : BridgeModuleProvider {
    override val group = "calendar"

    override val catalog = CalendarCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "calendar" to CalendarModule(host),
    )

    override val argSchemas = mapOf(
        "calendar.listCalendars" to ArgSchema(),
        "calendar.listEvents" to ArgSchema(stringMax = mapOf("calendarId" to 256)),
        "calendar.create" to ArgSchema(
            stringMax = mapOf("calendarId" to 256, "title" to 256, "description" to 4_096),
        ),
        "calendar.update" to ArgSchema(
            stringMax = mapOf("eventId" to 256, "title" to 256, "description" to 4_096),
        ),
        "calendar.delete" to ArgSchema(stringMax = mapOf("eventId" to 256)),
    )
}
