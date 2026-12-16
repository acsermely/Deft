package app.deft.bridge.calendar

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.CalendarCatalog

/** The `calendar` bridge module group. */
class CalendarProvider : BridgeModuleProvider {
    override val group = "calendar"

    override val catalog = CalendarCatalog.catalog
}
