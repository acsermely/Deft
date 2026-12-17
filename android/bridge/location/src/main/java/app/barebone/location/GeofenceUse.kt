package app.barebone.location

import android.Manifest
import android.content.Context
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.GeofenceSpec
import app.barebone.bridge.LocationSpec
import app.barebone.bridge.OsPermissions
import app.barebone.bridge.jsonArg
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted
import app.barebone.bridge.HostRepository
import app.barebone.special.SpecialUse
import kotlinx.serialization.json.JsonArray

/**
 * geofences (`location.geofenceAdd/Remove/List`, capability `location.background`) and the
 * "<App> is using: Your location all the time" notification while an app has one. Background watches
 * ([BackgroundLocation]) are shared with the play build and run inside a location `foreground.start` session.
 */
object GeofenceUse {
    /** The app holds both `location` and `location.background`. */
    suspend fun allowed(repository: HostRepository, webAppId: String): Boolean =
        repository.grantLevel(webAppId, Capability.LOCATION).isGranted() &&
            repository.grantLevel(webAppId, Capability.LOCATION_BACKGROUND).isGranted()

    suspend fun method(context: Context, request: BridgeRequest): BridgeOutcome? = when (request.method) {
        "location.geofenceAdd" -> add(context, request)
        "location.geofenceRemove" -> {
            val id = jsonArg(request.args, "id")
            if (id == null) {
                BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
            } else {
                val removed = Geofences.remove(context, request.webAppId, id)
                syncUse(context, request.webAppId)
                if (removed) BridgeOutcome.Ok() else BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "no such geofence")
            }
        }
        "location.geofenceList" ->
            BridgeOutcome.Ok(JsonArray(Geofences.list(context, request.webAppId).map { GeofenceSpec.geofenceJson(it) }))
        else -> null
    }

    private suspend fun add(context: Context, request: BridgeRequest): BridgeOutcome {
        val fence = when (val p = GeofenceSpec.parseGeofence(request.args, System.currentTimeMillis())) {
            is LocationSpec.Parsed.Ok -> p.value
            is LocationSpec.Parsed.Bad -> return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, p.message)
        }
        OsPermissions.ensure(
            context,
            request.webAppId, request.background,
            listOf(Manifest.permission.ACCESS_FINE_LOCATION),
            "Android has not given Barebone the precise location permission",
        )?.let { return it }
        // Without "Allow all the time" Android checks geofences only while the launcher is in front.
        if (!Geofences.hasBackgroundLocation(context)) {
            return BridgeOutcome.Err(
                BridgeErrors.OS_PERMISSION_MISSING,
                "Set Barebone's location to \"Allow all the time\" from the app's card on the dashboard",
            )
        }
        return when (val r = Geofences.add(context, request.webAppId, fence)) {
            Geofences.AddResult.Added -> {
                syncUse(context, request.webAppId)
                BridgeOutcome.Ok()
            }
            Geofences.AddResult.TooMany ->
                BridgeOutcome.Err(BridgeErrors.IN_USE, "at most ${GeofenceSpec.MAX_GEOFENCES} geofences; remove one first")
            is Geofences.AddResult.Failed -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, r.message)
        }
    }

    /** After a grant changed to "no": removes the app's geofences when it lost `location` or `location.background`. */
    suspend fun recheckGrants(context: Context, repository: HostRepository, webAppId: String) {
        if (allowed(repository, webAppId)) return
        Geofences.removeAll(context, webAppId)
        syncUse(context, webAppId)
    }

    /**
     * Registers the stored geofences again and shows their "is using" notification: after boot
     * (Android forgets proximity alerts) and when the launcher process starts (an update or a
     * force stop drops them too). Apps that are gone or lost a grant lose their geofences.
     */
    suspend fun restore(context: Context, repository: HostRepository) {
        val ctx = context.applicationContext
        Geofences.restoreAll(ctx) { id -> repository.getApp(id) != null && allowed(repository, id) }
        for (id in Geofences.apps(ctx)) syncUse(ctx, id)
    }

    /** Uninstall: geofences and the notification go. */
    fun forgetApp(context: Context, webAppId: String) {
        Geofences.removeAll(context, webAppId)
        SpecialUse.stop(context, webAppId, Capability.LOCATION_BACKGROUND)
    }

    /** Shows the "is using" notification while the app has a geofence, else hides it. */
    suspend fun syncUse(context: Context, webAppId: String) {
        val ctx = context.applicationContext
        if (Geofences.has(ctx, webAppId)) {
            if (!SpecialUse.isActive(webAppId, Capability.LOCATION_BACKGROUND)) {
                SpecialUse.start(ctx, webAppId, Capability.LOCATION_BACKGROUND)
            }
        } else {
            SpecialUse.stop(ctx, webAppId, Capability.LOCATION_BACKGROUND)
        }
    }
}
