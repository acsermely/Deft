package app.deft.bridge.files

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.FilesCatalog
import app.deft.bridge.modules.FilesModule

/** The `files` bridge module group. */
class FilesProvider : BridgeModuleProvider {
    override val group = "files"

    override val catalog = FilesCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "files" to FilesModule(host),
    )

    override val argSchemas = mapOf(
        "files.pickTree" to ArgSchema(),
        "files.pickMedia" to ArgSchema(stringMax = mapOf("mime" to 256)),
        "files.listVolumes" to ArgSchema(),
        "files.listDir" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.stat" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.read" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.write" to ArgSchema(
            stringMax = mapOf("path" to 8_192, "content" to 512 * 1024, "base64" to 400_000),
        ),
        "files.copy" to ArgSchema(
            stringMax = mapOf("from" to 8_192, "to" to 8_192),
        ),
        "files.move" to ArgSchema(
            stringMax = mapOf("from" to 8_192, "to" to 8_192),
        ),
        "files.rename" to ArgSchema(
            stringMax = mapOf("path" to 8_192, "name" to 256),
        ),
        "files.delete" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.share" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.openWith" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.saveAs" to ArgSchema(
            stringMax = mapOf("name" to 256, "mime" to 256, "base64" to 7_000_000),
        ),
    )
}
