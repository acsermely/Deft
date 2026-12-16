package app.deft.bridge.roles_assistant

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.RolesAssistantCatalog

/** The `roles-assistant` bridge module group. */
class RolesAssistantProvider : BridgeModuleProvider {
    override val group = "roles-assistant"

    override val catalog = RolesAssistantCatalog.catalog
}
