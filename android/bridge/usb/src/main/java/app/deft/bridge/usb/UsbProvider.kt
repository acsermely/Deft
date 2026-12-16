package app.deft.bridge.usb

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.UsbCatalog
import app.deft.bridge.modules.UsbModule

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
            stringMax = mapOf("deviceName" to 256, "base64" to 90_000),
        ),
        "usb.bulkTransfer" to ArgSchema(stringMax = mapOf("deviceName" to 256, "base64" to 90_000)),
        "usb.interruptTransfer" to ArgSchema(stringMax = mapOf("deviceName" to 256, "base64" to 90_000)),
    )
}
