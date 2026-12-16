package app.deft.bridge.sensors

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.SensorsCatalog

/** The `sensors` bridge module group. */
class SensorsProvider : BridgeModuleProvider {
    override val group = "sensors"

    override val catalog = SensorsCatalog.catalog
}
