package app.barebone.bridge.bluetooth

import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.BluetoothCatalog
import app.barebone.bridge.modules.BluetoothModule

/** The `bluetooth` bridge module group. */
class BluetoothProvider : BridgeModuleProvider {
    override val group = "bluetooth"

    override val catalog = BluetoothCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        // One module (one radio owner, one set of connections) serves ble.*, android.ble.* and android.bluetooth.serial.*.
        *BluetoothModule(host).let { m -> arrayOf("ble" to m, "android.ble" to m, "android.bluetooth" to m) },
    )
}
