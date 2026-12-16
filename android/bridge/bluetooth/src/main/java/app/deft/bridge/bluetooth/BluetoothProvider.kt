package app.deft.bridge.bluetooth

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.BluetoothCatalog

/** The `bluetooth` bridge module group. */
class BluetoothProvider : BridgeModuleProvider {
    override val group = "bluetooth"

    override val catalog = BluetoothCatalog.catalog
}
