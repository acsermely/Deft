package app.barebone.bridge.usb

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.UsbCatalog
import app.barebone.bridge.modules.UsbModule

/** The `usb` bridge module group. */
class UsbProvider : BridgeModuleProvider {
    override val group = "usb"

    override val catalog = UsbCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "usb" to UsbModule(host),
    )

    override val argSchemas = mapOf(
        "usb.list" to ArgSchema(),
        "usb.requestPermission" to ArgSchema(stringMax = mapOf("deviceName" to 256)),
        "usb.open" to ArgSchema(stringMax = mapOf("deviceName" to 256)),
        "usb.close" to ArgSchema(stringMax = mapOf("deviceName" to 256)),
        "usb.claimInterface" to ArgSchema(stringMax = mapOf("deviceName" to 256)),
        "usb.releaseInterface" to ArgSchema(stringMax = mapOf("deviceName" to 256)),
        "usb.controlTransfer" to ArgSchema(
            stringMax = mapOf("deviceName" to 256, "data" to 90_000),
        ),
        "usb.bulkTransfer" to ArgSchema(stringMax = mapOf("deviceName" to 256, "data" to 90_000)),
        "usb.interruptTransfer" to ArgSchema(stringMax = mapOf("deviceName" to 256, "data" to 90_000)),
    )
}
