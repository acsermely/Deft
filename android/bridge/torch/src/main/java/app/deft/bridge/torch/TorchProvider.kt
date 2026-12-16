package app.deft.bridge.torch

import app.deft.bridge.modules.TorchModule
import app.deft.bridge.modules.TorchState
import app.deft.bridge.gen.TorchCatalog
import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.catalog.Capability

/** The `torch` bridge module: the back camera flashlight. */
class TorchProvider : BridgeModuleProvider {
    override val group = "torch"

    override val catalog = TorchCatalog.catalog

    override fun modules(host: BridgeHost) = listOf("torch" to TorchModule(host))

    override val argSchemas = mapOf(
        "torch.set" to ArgSchema(stringMax = mapOf("on" to 8, "level" to 4)),
        "torch.state" to ArgSchema(),
    )

    override fun leftScreen(webAppId: String, context: Context) = TorchState.offFor(webAppId, context)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.TORCH !in granted) TorchState.offFor(webAppId, context)
    }
}
