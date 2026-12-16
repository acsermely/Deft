package app.deft.bridge.auth

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AuthCatalog
import app.deft.bridge.modules.AuthModule

/** The `auth` bridge module group. */
class AuthProvider : BridgeModuleProvider {
    override val group = "auth"

    override val catalog = AuthCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "auth" to AuthModule(host),
    )

    override val argSchemas = mapOf(
        // A sign-in URL is at most 8 KiB; the nonce is 32 hex characters.
        "auth.prepare" to ArgSchema(),
        "auth.start" to ArgSchema(stringMax = mapOf("url" to 8_192, "nonce" to 32)),
    )

    // --- hand-written ---

    // A sign-in whose Custom Tab the user closed without finishing ends when the app comes back.
    override fun onScreen(webAppId: String) = AuthModule.hostResumed(webAppId)
}
