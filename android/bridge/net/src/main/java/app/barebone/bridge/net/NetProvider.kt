package app.barebone.bridge.net

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.NetFetchSpec
import app.barebone.bridge.gen.NetCatalog
import app.barebone.bridge.modules.NetFetchModule
import app.barebone.bridge.modules.NetModule

/** The `net` bridge module group. */
class NetProvider : BridgeModuleProvider {
    override val group = "net"

    override val catalog = NetCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "net" to app.barebone.bridge.CompositeModule(listOf(NetModule(host), NetFetchModule(host))),
    )

    override val argSchemas = mapOf(
        "net.fetch" to ArgSchema(stringMax = mapOf("url" to NetFetchSpec.MAX_URL)),
        "net.discover" to ArgSchema(stringMax = mapOf("type" to 64)),
        "net.discoverStop" to ArgSchema(),
        "net.resolve" to ArgSchema(stringMax = mapOf("name" to 256, "type" to 64)),
        "net.tcpConnect" to ArgSchema(stringMax = mapOf("host" to 253, "port" to 8, "timeoutMs" to 8)),
        // Base64 of at most 64 KiB (65,536 bytes is 87,384 characters).
        "net.tcpSend" to ArgSchema(stringMax = mapOf("socketId" to 32, "data" to 88_000)),
        "net.udpSend" to ArgSchema(
            stringMax = mapOf("host" to 253, "port" to 8, "data" to 88_000),
        ),
        "net.udpListen" to ArgSchema(stringMax = mapOf("port" to 8)),
        "net.close" to ArgSchema(stringMax = mapOf("socketId" to 32)),
    )
}
