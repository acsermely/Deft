package app.deft.bridge.clipboard

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ClipboardCatalog
import app.deft.bridge.modules.ClipboardModule
import app.deft.catalog.Capability

/** The `clipboard` bridge module group. */
class ClipboardProvider : BridgeModuleProvider {
    override val group = "clipboard"

    override val catalog = ClipboardCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "clipboard" to ClipboardModule(host),
    )

    override val argSchemas = mapOf(
        "clipboard.readText" to ArgSchema(),
        "clipboard.watchStart" to ArgSchema(),
        "clipboard.watchStop" to ArgSchema(),
    )

    // --- hand-written ---

    override fun leftScreen(webAppId: String, context: Context) = ClipboardModule.stopFor(webAppId)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        // The clipboard listeners are main-thread only.
        if (Capability.CLIPBOARD_WATCH !in granted) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { ClipboardModule.stopFor(webAppId) }
        }
    }
}
