package app.deft.bridge.wifi

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.WifiCatalog
import app.deft.bridge.modules.WifiModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The `wifi` bridge module group. */
class WifiProvider : BridgeModuleProvider {
    override val group = "wifi"

    override val catalog = WifiCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "wifi" to WifiModule(host),
    )

    override val argSchemas = mapOf(
        "wifi.scan" to ArgSchema(),
        "wifi.info" to ArgSchema(),
        "wifi.openPanel" to ArgSchema(),
        "wifi.suggest" to ArgSchema(stringMax = mapOf("ssid" to 128, "passphrase" to 64)),
    )

    // --- hand-written ---

    override val alwaysConfirm = setOf("wifi.suggest")

    override fun confirmSummary(method: String, args: JsonObject): String? = when (method) {
        "wifi.suggest" -> "Suggest the Wi-Fi network ${(args["ssid"] as? JsonPrimitive)?.contentOrNull.orEmpty()} for this phone to join" +
            if (args["passphrase"] != null) " (with a password)." else " (open network, no password)."
        else -> null
    }
}
