package app.barebone.bridge.nfc

import android.content.Context
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.gen.NfcCatalog
import app.barebone.bridge.modules.NfcModule
import app.barebone.catalog.Capability
import app.barebone.nfc.BareboneHostApduService
import kotlinx.serialization.json.JsonObject

/** The `nfc` bridge module group. */
class NfcProvider : BridgeModuleProvider {
    override val group = "nfc"

    override val catalog = NfcCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "nfc" to NfcModule(host),
    )

    override val argSchemas = mapOf(
        "nfc.read" to ArgSchema(),
        "nfc.scanStart" to ArgSchema(),
        "nfc.scanStop" to ArgSchema(),
        "nfc.writeNdef" to ArgSchema(stringMax = mapOf("tagId" to 256), arrayMax = mapOf("records" to 16)),
        "nfc.hceRegister" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "nfc.hceUnregister" to ArgSchema(),
        "nfc.hceRespond" to ArgSchema(stringMax = mapOf("requestId" to 256, "data" to 6_000)),
        "nfc.makeReadOnly" to ArgSchema(stringMax = mapOf("tagId" to 256)),
        "nfc.transceive" to ArgSchema(stringMax = mapOf("tagId" to 256, "tech" to 32, "data" to 6_000)),
    )

    // --- hand-written ---
    /** Irreversible: confirmed every time, even right after a tap. */
    override val alwaysConfirm = setOf("nfc.makeReadOnly")

    override fun confirmSummary(method: String, args: JsonObject): String? =
        if (method == "nfc.makeReadOnly") "Lock this NFC tag read-only. This cannot be undone." else null

    /** With no `nfc.hce` holder its AIDs go (Android keeps dynamic AIDs across restarts). */
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (HostRuntime.repository.hceHolderId() == null) runCatching { BareboneHostApduService.clearAids(context) }
    }

    /** The old holder's AIDs must not reach the new holder. */
    override fun holderDisplaced(context: Context, group: String) {
        if (group == Capability.NFC_HCE.exclusiveGroup) runCatching { BareboneHostApduService.clearAids(context) }
    }
}
