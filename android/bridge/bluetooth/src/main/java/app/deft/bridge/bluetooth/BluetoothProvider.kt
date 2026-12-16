package app.deft.bridge.bluetooth

import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.BluetoothCatalog
import app.deft.bridge.modules.BluetoothModule

/** The `bluetooth` bridge module group. */
class BluetoothProvider : BridgeModuleProvider {
    override val group = "bluetooth"

    override val catalog = BluetoothCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "bluetooth" to BluetoothModule(host),
    )
}
