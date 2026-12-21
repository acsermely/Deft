package app.barebone.bridge.develop

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.DevelopCatalog
import app.barebone.bridge.modules.DevelopModule

/** The `develop` bridge module group. */
class DevelopProvider : BridgeModuleProvider {
    override val group = "develop"

    override val catalog = DevelopCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "develop" to DevelopModule(),
    )

    // A preview and the Apply screen are the launcher's own screens: never from a background run.
    override val uiMethods = setOf("develop.preview", "develop.apply")

    override val argSchemas: Map<String, ArgSchema> = run {
        val slug = 64
        val path = 512
        mapOf(
            "develop.list" to ArgSchema(),
            "develop.create" to ArgSchema(stringMax = mapOf("name" to slug)),
            "develop.import" to ArgSchema(stringMax = mapOf("slug" to slug)),
            "develop.files" to ArgSchema(stringMax = mapOf("slug" to slug)),
            "develop.read" to ArgSchema(stringMax = mapOf("slug" to slug, "path" to path)),
            "develop.grep" to ArgSchema(stringMax = mapOf("slug" to slug, "pattern" to 1_000, "glob" to 256)),
            "develop.glob" to ArgSchema(stringMax = mapOf("slug" to slug, "pattern" to 512)),
            "develop.write" to ArgSchema(stringMax = mapOf("slug" to slug, "path" to path, "content" to DevelopSpec.MAX_TEXT_FILE)),
            "develop.edit" to ArgSchema(
                stringMax = mapOf("slug" to slug, "path" to path, "oldText" to DevelopSpec.MAX_TEXT_FILE, "newText" to DevelopSpec.MAX_TEXT_FILE),
            ),
            "develop.delete" to ArgSchema(stringMax = mapOf("slug" to slug, "path" to path)),
            "develop.staged" to ArgSchema(stringMax = mapOf("slug" to slug)),
            "develop.discard" to ArgSchema(stringMax = mapOf("slug" to slug)),
            "develop.lint" to ArgSchema(stringMax = mapOf("slug" to slug)),
            "develop.preview" to ArgSchema(stringMax = mapOf("slug" to slug)),
            "develop.apply" to ArgSchema(stringMax = mapOf("slug" to slug)),
        )
    }
}
