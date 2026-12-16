package app.deft.bridge.a11y

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.A11yCatalog

/** The `a11y` bridge module group. */
class A11yProvider : BridgeModuleProvider {
    override val group = "a11y"

    override val catalog = A11yCatalog.catalog
}
