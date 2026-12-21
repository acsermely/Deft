package app.barebone.bridge.files

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.FilesCatalog
import app.barebone.bridge.modules.FilesModule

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
        "files.grep" to ArgSchema(stringMax = mapOf("path" to 8_192, "pattern" to 1_000, "glob" to 256)),
        "files.glob" to ArgSchema(stringMax = mapOf("path" to 8_192, "pattern" to 512)),
        "files.edit" to ArgSchema(
            stringMax = mapOf("path" to 8_192, "oldText" to 512 * 1024, "newText" to 512 * 1024),
        ),
        "files.append" to ArgSchema(stringMax = mapOf("path" to 8_192, "content" to 512 * 1024)),
        "files.mkdir" to ArgSchema(stringMax = mapOf("path" to 8_192)),
        "files.write" to ArgSchema(
            stringMax = mapOf("path" to 8_192, "content" to 512 * 1024, "data" to 400_000),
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
            stringMax = mapOf("name" to 256, "mime" to 256, "data" to 7_000_000),
        ),
    )
}
