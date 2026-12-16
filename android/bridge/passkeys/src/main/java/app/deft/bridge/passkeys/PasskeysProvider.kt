package app.deft.bridge.passkeys

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.PasskeyPolicy
import app.deft.bridge.gen.PasskeysCatalog
import app.deft.bridge.modules.PasskeysModule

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
