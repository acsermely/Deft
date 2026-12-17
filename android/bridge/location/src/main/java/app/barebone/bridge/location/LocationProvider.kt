package app.barebone.bridge.location

import android.content.Context
import android.util.Log
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.GeofenceSpec
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.gen.LocationCatalog
import app.barebone.bridge.modules.LocationModule
import app.barebone.catalog.Capability
import app.barebone.location.BackgroundLocation
import app.barebone.location.GeofenceUse

/** The `location` bridge module group. */
class LocationProvider : BridgeModuleProvider {
    override val group = "location"

    override val catalog = LocationCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "location" to LocationModule(host),
    )

    override val argSchemas = mapOf(
        // Numbers are checked in LocationSpec; ids are short names.
        "location.watchBackground" to ArgSchema(stringMax = mapOf("intervalMs" to 24, "minDistanceM" to 24)),
        "location.watchStop" to ArgSchema(stringMax = mapOf("watchId" to 32)),
        "location.geofenceAdd" to ArgSchema(
            stringMax = mapOf(
                "id" to GeofenceSpec.ID_MAX, "lat" to 32, "lng" to 32, "radiusM" to 24, "expiresMs" to 24,
            ),
        ),
        "location.geofenceRemove" to ArgSchema(stringMax = mapOf("id" to GeofenceSpec.ID_MAX)),
        "location.geofenceList" to ArgSchema(),
    )

    // --- hand-written ---
    /** Geofences are proximity alerts, which an update or a force stop drops: register them again, off the main thread. */
    override fun onAppStarted(context: Context) {
        Thread {
            runCatching { kotlinx.coroutines.runBlocking { GeofenceUse.restore(context, HostRuntime.repository) } }
                .onFailure { Log.w("LocationProvider", "geofence restore failed", it) }
        }.start()
    }

    /** Android forgets proximity alerts on reboot. */
    override suspend fun onBoot(context: Context) {
        GeofenceUse.restore(context, HostRuntime.repository)
    }

    /** Watches end without `location`; geofences end without `location` or `location.background`. */
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        runCatching { BackgroundLocation.recheckGrants(context, HostRuntime.repository, webAppId) }
        runCatching { GeofenceUse.recheckGrants(context, HostRuntime.repository, webAppId) }
    }

    override fun onUninstall(context: Context, webAppId: String) {
        runCatching { BackgroundLocation.forgetApp(context, webAppId) }
        runCatching { GeofenceUse.forgetApp(context, webAppId) }
    }
}
