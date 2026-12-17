package app.barebone.bridge

import app.barebone.BareboneApp

/**
 * Review: live listeners that run while the app is on screen end as soon as the grant they need is gone, not only
 * when the app leaves the screen. Called from every revoke path and on uninstall. Each bridge module stops what it
 * runs for the app ([BridgeModuleProvider.grantsChanged]).
 */
object RevokeStops {
    suspend fun recheck(webAppId: String) {
        val granted = BareboneApp.instance.repository.grantedCapabilities(webAppId).toSet()
        BridgeModules.grantsChanged(BareboneApp.instance, webAppId, granted)
    }
}
