package app.barebone

import app.barebone.bridge.BridgeModules

/** The app's unit tests read the catalog of the full build; BareboneApp.onCreate installs it on a phone. */
object TestProviders {
    init {
        BridgeModules.install(BridgeProviders.all)
    }

    fun install() = Unit
}
