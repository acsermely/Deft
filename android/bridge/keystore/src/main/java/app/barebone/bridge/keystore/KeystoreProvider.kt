package app.barebone.bridge.keystore

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.KeystoreAliases
import app.barebone.bridge.gen.KeystoreCatalog
import app.barebone.bridge.modules.KeystoreModule
import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The `keystore` bridge module group. */
class KeystoreProvider : BridgeModuleProvider {
    override val group = "keystore"

    override val catalog = KeystoreCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "keystore" to KeystoreModule(host),
    )

    override val argSchemas = mapOf(
        "keystore.generate" to ArgSchema(
            stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "alg" to 16, "requireBiometric" to 8, "validitySeconds" to 8),
        ),
        "keystore.sign" to ArgSchema(stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "data" to 400_000)),
        "keystore.encrypt" to ArgSchema(stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "data" to 400_000)),
        "keystore.decrypt" to ArgSchema(
            stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "iv" to 64, "ciphertext" to 400_000),
        ),
        "keystore.list" to ArgSchema(),
        "keystore.delete" to ArgSchema(stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH)),
    )

    // --- hand-written ---

    override val alwaysConfirm = setOf("keystore.delete")

    override fun confirmSummary(method: String, args: JsonObject): String? = when (method) {
        "keystore.delete" -> "Delete the key ${(args["alias"] as? JsonPrimitive)?.contentOrNull.orEmpty()}. " +
            "Anything locked with it can no longer be opened. This cannot be undone."
        else -> null
    }

    // Review: the app's Keystore keys go with its last installed row.
    override fun onOriginGone(context: Context, originId: String) = KeystoreModule.forgetOwner(originId)
}
