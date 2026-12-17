package app.barebone.bridge.roles_assistant

import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.RolesAssistantCatalog

/** The `roles-assistant` bridge module group. */
class RolesAssistantProvider : BridgeModuleProvider {
    override val group = "roles-assistant"

    override val catalog = RolesAssistantCatalog.catalog
}
