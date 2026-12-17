package app.barebone.bridge

import app.barebone.bridge.gen.CoreCatalog

/** The capabilities that need no bridge call: the standard web APIs the launcher grants (camera, microphone, haptics, ...). */
class CoreProvider : BridgeModuleProvider {
    override val group = "core"

    override val catalog = CoreCatalog.catalog
}
