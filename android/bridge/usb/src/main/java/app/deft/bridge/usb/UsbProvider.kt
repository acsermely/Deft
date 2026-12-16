package app.deft.bridge.usb

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.UsbCatalog

/** The `usb` bridge module group. */
class UsbProvider : BridgeModuleProvider {
    override val group = "usb"

    override val catalog = UsbCatalog.catalog
}
