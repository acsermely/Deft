package app.deft.bridge.push

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.catalog.Capability
import app.deft.push.PushRegistry
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.PushCatalog
import app.deft.bridge.modules.PushModule

/** The `push` bridge module group. */
class PushProvider : BridgeModuleProvider {
    override val group = "push"

    override val catalog = PushCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "push" to PushModule(host),
    )

    override val argSchemas = mapOf(
        "push.register" to ArgSchema(),
        "push.unregister" to ArgSchema(),
        "push.status" to ArgSchema(),
    )

    // --- hand-written ---

    // Revoking `push` unregisters the app's push endpoint.
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.PUSH !in granted) PushRegistry.unregister(context, webAppId)
    }

    // The distributor stops accepting messages for the app.
    override fun onUninstall(context: Context, webAppId: String) = PushRegistry.unregister(context, webAppId)
}
