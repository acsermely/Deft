package app.deft.bridge.location

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.LocationCatalog

/** The `location` bridge module group. */
class LocationProvider : BridgeModuleProvider {
    override val group = "location"

    override val catalog = LocationCatalog.catalog
}
