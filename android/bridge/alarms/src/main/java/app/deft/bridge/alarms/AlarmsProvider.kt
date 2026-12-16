package app.deft.bridge.alarms

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AlarmsCatalog

/** The `alarms` bridge module group. */
class AlarmsProvider : BridgeModuleProvider {
    override val group = "alarms"

    override val catalog = AlarmsCatalog.catalog
}
