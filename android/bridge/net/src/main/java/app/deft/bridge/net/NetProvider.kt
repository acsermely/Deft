package app.deft.bridge.net

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.NetCatalog

/** The `net` bridge module group. */
class NetProvider : BridgeModuleProvider {
    override val group = "net"

    override val catalog = NetCatalog.catalog
}
