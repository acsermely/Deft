package app.deft.bridge.modules

import app.deft.flavor.FlavorFeatures
import android.Manifest
import android.content.Context
import app.deft.DeftApp
import app.deft.bridge.OsPermissions
import app.deft.bridge.SpecialAsk
import app.deft.bridge.BridgeErrors
import app.deft.bridge.BridgeModule
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
import app.deft.bridge.LocationSpec
import app.deft.bridge.jsonArg
import app.deft.catalog.Capability
import app.deft.catalog.isGranted
import app.deft.location.BackgroundLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

// DEVICE-UNCHECKED (location fgs): built and unit-tested, but the developer has not checked it on a
// real device yet. Check: a track records with the screen off while a location fgs session runs
// (fgs.start type location), and the watch stops when that session ends. Remove this note once checked.
/**
 * `location.watchBackground` / `location.watchStop` (capability `location`): fixes while the app is
 * not on screen, through Android's own LocationManager (no Google services). Foreground location
 * stays the standard `navigator.geolocation`.
 *
 * `watchBackground` works only while the same app's `fgs.start {type: "location"}` service runs
 * (otherwise an error says to start one) and ends with that session.
 */
class LocationModule(private val context: Context) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = withContext(Dispatchers.IO) {
        val repo = DeftApp.instance.repository
        if (!repo.grantLevel(request.webAppId, Capability.LOCATION).isGranted()) {
            // The plain location grant is asked at the point of use (the consent screen, this capability only).
            val ask = SpecialAsk.ensure(
                context, repo, request.webAppId, Capability.LOCATION, request.background, needSystem = false,
                code = BridgeErrors.NOT_GRANTED, message = "location.watchBackground needs the location grant",
            )
            if (ask is SpecialAsk.Outcome.Refused) return@withContext ask.err
        }
        when (request.method) {
            "location.watchBackground" -> watch(request)
            "location.watchStop" -> {
                val id = jsonArg(request.args, "watchId")
                    ?: return@withContext BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "watchId required")
                if (BackgroundLocation.stop(context, request.webAppId, id)) BridgeOutcome.Ok()
                else BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "no such watch")
            }
            // Full build: geofences (location.background).
            else -> FlavorFeatures.locationMethod(context, request)
                ?: BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    private suspend fun watch(request: BridgeRequest): BridgeOutcome {
        val spec = when (val p = LocationSpec.parseWatch(request.args)) {
            is LocationSpec.Parsed.Ok -> p.value
            is LocationSpec.Parsed.Bad -> return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, p.message)
        }
        if (!BackgroundLocation.fgsLocationActive(request.webAppId)) {
            return BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, LocationSpec.NO_FGS)
        }
        if (BackgroundLocation.count(request.webAppId) >= LocationSpec.MAX_WATCHES) {
            return BridgeOutcome.Err(BridgeErrors.IN_USE, "at most ${LocationSpec.MAX_WATCHES} watches; stop one first")
        }
        OsPermissions.ensure(context, request.webAppId, request.background, listOf(Manifest.permission.ACCESS_COARSE_LOCATION), BackgroundLocation.NO_PERMISSION)
            ?.let { return it }
        return when (val r = BackgroundLocation.start(context, request.webAppId, spec)) {
            is BackgroundLocation.StartResult.Started -> {
                BridgeOutcome.Ok(buildJsonObject { put("watchId", JsonPrimitive(r.watchId)) })
            }
            is BackgroundLocation.StartResult.Failed -> {
                val code = when (r.message) {
                    BackgroundLocation.NO_PERMISSION -> BridgeErrors.OS_PERMISSION_MISSING
                    else -> BridgeErrors.UNSUPPORTED
                }
                BridgeOutcome.Err(code, r.message)
            }
        }
    }

}
