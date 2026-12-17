package app.barebone.bridge.passkeys

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.PasskeyPolicy
import app.barebone.bridge.gen.PasskeysCatalog
import app.barebone.bridge.modules.PasskeysModule

/** The `passkeys` bridge module group. */
class PasskeysProvider : BridgeModuleProvider {
    override val group = "passkeys"

    override val catalog = PasskeysCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "passkeys" to PasskeysModule(host),
    )

    override val argSchemas = mapOf(
        // WebAuthn options JSON, at most 16 KiB (PasskeyPolicy.MAX_REQUEST_BYTES also counts bytes).
        "passkeys.status" to ArgSchema(),
        "passkeys.create" to ArgSchema(stringMax = mapOf("requestJson" to PasskeyPolicy.MAX_REQUEST_BYTES)),
        "passkeys.get" to ArgSchema(stringMax = mapOf("requestJson" to PasskeyPolicy.MAX_REQUEST_BYTES)),
    )
}
