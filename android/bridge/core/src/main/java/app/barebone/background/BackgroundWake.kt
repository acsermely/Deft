package app.barebone.background

import android.content.Context
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.HostRepository
import app.barebone.bridge.HostRuntime
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted
import app.barebone.data.InstalledWebApp

// DEVICE-UNCHECKED (background triggers): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: boot, periodic and charging triggers fire.
// Remove this note once checked.
/**
 * Finds the apps a trigger wakes and hands it to the launcher's background runner. Apps
 * that do not declare the trigger or lack the `background` grant are skipped here, so a system
 * event does not write an audit row for every installed app; the runner checks again anyway.
 */
object BackgroundWake {
    suspend fun candidate(repository: HostRepository, app: InstalledWebApp): BackgroundTriggers.Candidate {
        val declares = Capability.BACKGROUND in app.requiredCapabilities
        return BackgroundTriggers.Candidate(
            webAppId = app.id,
            declaresCapability = declares,
            granted = declares && repository.grantLevel(app.id, Capability.BACKGROUND).isGranted(),
            triggers = if (declares) repository.backgroundTriggers(app) else emptyList(),
        )
    }

    /** The apps [name] wakes; with [only], just that app (an alarm's owner). */
    suspend fun targets(repository: HostRepository, name: String, only: String? = null): List<String> {
        val apps = if (only != null) listOfNotNull(repository.getApp(only)) else repository.allApps()
        val candidates = apps
            .filter { Capability.BACKGROUND in it.requiredCapabilities }
            .map { candidate(repository, it) }
        return BackgroundTriggers.targets(candidates, name)
    }

    /**
     * For receivers outside the bridge service: wakes the service if needed (see
     * [BridgeHost.backgroundTrigger]) and triggers each app [name] wakes.
     */
    suspend fun wake(context: Context, name: String, payloadJson: String, only: String? = null) {
        val repository = HostRuntime.repository
        for (id in targets(repository, name, only)) {
            BridgeHost.backgroundTrigger(context, id, name, payloadJson)
        }
    }
}
