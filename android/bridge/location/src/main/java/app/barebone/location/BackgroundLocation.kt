package app.barebone.location

import app.barebone.bridge.BridgeHost
import app.barebone.bridge.HostRuntime
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import app.barebone.background.AppForegroundService
import app.barebone.background.FgsType
import app.barebone.bridge.LocationSpec
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted
import app.barebone.bridge.HostRepository
import app.barebone.util.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

// DEVICE-UNCHECKED (location fgs): built and unit-tested, but the developer has not checked it on a
// real device yet. Check: a track records with the screen off while a location fgs session runs
// (foreground.start type location), and the watch stops when that session ends. Remove this note once checked.
/**
 * `location.watchBackground` watches. Each one listens to Android's own GPS and
 * network providers ([LocationManager], no Google services) and only while the app's foreground
 * service of type `location` runs (`foreground.start`): it ends when that service stops or changes type,
 * when `location` is turned off, and on uninstall. Android lets a location foreground service read
 * location with the screen off, so no "Allow all the time" permission is involved. Fixes go to the
 * app as `location.fix`. The foreground service's own notification is the user's cue.
 */
object BackgroundLocation {
    const val EVENT_FIX = "location.fix"

    private class Watch(
        val id: String,
        val webAppId: String,
        val spec: LocationSpec.Watch,
    ) {
        @Volatile var lastGpsAt = 0L
        lateinit var listener: LocationListener
    }

    private val watches = ConcurrentHashMap<String, Watch>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()

    @Volatile private var listening = false

    private val fgsListener = AppForegroundService.Listener { webAppId, active ->
        if (!active || !fgsLocationActive(webAppId)) stopAll(HostRuntime.application, webAppId)
    }

    private fun listenToFgs() {
        if (listening) return
        synchronized(this) {
            if (listening) return
            AppForegroundService.addListener(fgsListener)
            listening = true
        }
    }

    /** The app holds `location`. */
    suspend fun allowed(repository: HostRepository, webAppId: String): Boolean =
        repository.grantLevel(webAppId, Capability.LOCATION).isGranted()

    /** The app's foreground service runs with type `location` (the only time a watch may exist). */
    fun fgsLocationActive(webAppId: String): Boolean {
        val s = AppForegroundService.session(webAppId)
        return LocationSpec.sessionError(s?.running == true, s?.type == FgsType.LOCATION) == null
    }

    fun count(webAppId: String): Int = watches.values.count { it.webAppId == webAppId }

    private fun has(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    sealed class StartResult {
        data class Started(val watchId: String) : StartResult()
        data class Failed(val message: String) : StartResult()
    }

    fun start(context: Context, webAppId: String, spec: LocationSpec.Watch): StartResult {
        val ctx = context.applicationContext
        val lm = ctx.getSystemService(LocationManager::class.java)
            ?: return StartResult.Failed("This phone has no location service")
        val fine = has(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = fine || has(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!coarse) return StartResult.Failed(NO_PERMISSION)
        val available = lm.allProviders.toSet()
        val providers = buildList {
            if (fine && LocationManager.GPS_PROVIDER in available) add(LocationManager.GPS_PROVIDER)
            if (LocationManager.NETWORK_PROVIDER in available) add(LocationManager.NETWORK_PROVIDER)
        }
        if (providers.isEmpty()) return StartResult.Failed("This phone has no GPS or network location")
        listenToFgs()
        val watch = Watch(newId(), webAppId, spec)
        watch.listener = LocationListener { loc -> onFix(watch, loc) }
        var registered = 0
        for (p in providers) {
            try {
                lm.requestLocationUpdates(p, spec.intervalMs, spec.minDistanceM, watch.listener, Looper.getMainLooper())
                registered++
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
        if (registered == 0) {
            lm.removeUpdates(watch.listener)
            return StartResult.Failed(NO_PERMISSION)
        }
        watches[watch.id] = watch
        // The service may have stopped while the listener was being added.
        if (!fgsLocationActive(webAppId)) {
            stop(ctx, webAppId, watch.id)
            return StartResult.Failed(NO_FGS)
        }
        return StartResult.Started(watch.id)
    }

    /** Ends one watch; false when the app has none with this id. */
    fun stop(context: Context, webAppId: String, watchId: String): Boolean {
        val w = watches[watchId]?.takeIf { it.webAppId == webAppId } ?: return false
        watches.remove(watchId)
        runCatching { context.applicationContext.getSystemService(LocationManager::class.java)?.removeUpdates(w.listener) }
        return true
    }

    /** Ends every watch of the app (service stopped, grant off, uninstall). */
    fun stopAll(context: Context, webAppId: String) {
        val lm = context.applicationContext.getSystemService(LocationManager::class.java)
        for (w in watches.values.filter { it.webAppId == webAppId }) {
            watches.remove(w.id)
            runCatching { lm?.removeUpdates(w.listener) }
        }
    }

    /** After a grant changed to "no": ends the app's watches when it lost `location`. */
    suspend fun recheckGrants(context: Context, repository: HostRepository, webAppId: String) {
        if (!allowed(repository, webAppId)) stopAll(context, webAppId)
    }

    /** Uninstall: the app's watches go. */
    fun forgetApp(context: Context, webAppId: String) {
        stopAll(context, webAppId)
    }

    private fun onFix(watch: Watch, loc: Location) {
        if (watches[watch.id] !== watch) return
        val provider = loc.provider ?: return
        val now = System.currentTimeMillis()
        if (!LocationSpec.acceptFix(provider, now, watch.lastGpsAt, watch.spec.intervalMs)) return
        if (provider == LocationManager.GPS_PROVIDER) watch.lastGpsAt = now
        val fix = LocationSpec.Fix(
            lat = loc.latitude,
            lng = loc.longitude,
            accuracy = if (loc.hasAccuracy()) loc.accuracy else null,
            altitude = if (loc.hasAltitude()) loc.altitude else null,
            speed = if (loc.hasSpeed()) loc.speed else null,
            bearing = if (loc.hasBearing()) loc.bearing else null,
            time = loc.time,
            provider = provider,
        )
        val payload = LocationSpec.fixPayload(watch.id, fix)
        scope.launch {
            val svc = BridgeHost.instanceOrNull()
            if (svc != null) svc.emit(watch.webAppId, EVENT_FIX, payload)
            else HostRuntime.repository.enqueueEvent(watch.webAppId, EVENT_FIX, payload)
        }
    }

    private fun newId(): String {
        val b = ByteArray(8)
        random.nextBytes(b)
        return "w" + b.toHex()
    }

    const val NO_FGS = LocationSpec.NO_FGS
    const val NO_PERMISSION = "Android has not given Barebone the location permission"
}
