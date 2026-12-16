package app.deft.bridge.files

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.FilesCatalog

/** The `files` bridge module group. */
class FilesProvider : BridgeModuleProvider {
    override val group = "files"

    override val catalog = FilesCatalog.catalog
}
