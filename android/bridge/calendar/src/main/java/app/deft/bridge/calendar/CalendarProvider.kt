package app.deft.bridge.calendar

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.CalendarCatalog
import app.deft.bridge.modules.CalendarModule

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
