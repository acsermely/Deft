package app.deft.bridge.nfc

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.HostRuntime
import app.deft.bridge.gen.NfcCatalog
import app.deft.bridge.modules.NfcModule
import app.deft.catalog.Capability
import app.deft.nfc.DeftHostApduService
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
        "nfc.hceRespond" to ArgSchema(stringMax = mapOf("requestId" to 256, "base64" to 6_000)),
        "nfc.makeReadOnly" to ArgSchema(stringMax = mapOf("tagId" to 256)),
        "nfc.transceive" to ArgSchema(stringMax = mapOf("tagId" to 256, "tech" to 32, "base64" to 6_000)),
    )

    // --- hand-written ---
    /** Irreversible: confirmed every time, even right after a tap. */
    override val alwaysConfirm = setOf("nfc.makeReadOnly")

    override fun confirmSummary(method: String, args: JsonObject): String? =
        if (method == "nfc.makeReadOnly") "Lock this NFC tag read-only. This cannot be undone." else null

    /** With no `nfc.hce` holder its AIDs go (Android keeps dynamic AIDs across restarts). */
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (HostRuntime.repository.hceHolderId() == null) runCatching { DeftHostApduService.clearAids(context) }
    }

    /** The old holder's AIDs must not reach the new holder. */
    override fun holderDisplaced(context: Context, group: String) {
        if (group == Capability.NFC_HCE.exclusiveGroup) runCatching { DeftHostApduService.clearAids(context) }
    }
}
