package app.barebone.bridge.auth

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.AuthCatalog
import app.barebone.bridge.modules.AuthModule

/** The `auth` bridge module group. */
class AuthProvider : BridgeModuleProvider {
    override val group = "auth"

    override val catalog = AuthCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "auth" to AuthModule(host),
    )

    override val argSchemas = mapOf(
        // A sign-in URL is at most 8 KiB; the nonce is 32 hex characters.
        "auth.prepare" to ArgSchema(stringMax = mapOf("redirect" to 16)),
        "auth.start" to ArgSchema(stringMax = mapOf("url" to 8_192, "nonce" to 32)),
    )

    // --- hand-written ---

    // A sign-in whose Custom Tab the user closed without finishing ends when the app comes back.
    override fun onScreen(webAppId: String) = AuthModule.hostResumed(webAppId)
}
