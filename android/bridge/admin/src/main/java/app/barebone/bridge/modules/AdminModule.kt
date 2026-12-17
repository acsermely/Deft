package app.barebone.bridge.modules

import app.barebone.bridge.HostRuntime
import android.app.admin.DevicePolicyManager
import android.content.Context
import app.barebone.admin.BareboneDeviceAdminReceiver
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.catalog.Capability
import app.barebone.admin.AdminSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// DEVICE-UNCHECKED (extra roles (browser, assistant, IME, wallpaper, device admin)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: each role can be granted to one origin and reverted in system settings.
// Remove this note once checked.
/**
 * `android.admin.*` (SPECIAL exclusive `android.admin`): lock the screen through the launcher's
 * device admin, which can do nothing else (no wipe). Only the holder of group `device-admin` gets
 * here (the grant check in `BridgeService.invoke`; checked again). Works from the app on screen and
 * from background runs (lock on a trigger, such as leaving a place); at most one lock every
 * [AdminSpec.LOCK_MIN_INTERVAL_MS], so a misbehaving app cannot keep the user out of the phone.
 */
class AdminModule(private val context: Context) : BridgeModule {
    @Volatile private var lastLock: Long? = null

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = withContext(Dispatchers.IO) {
        val group = Capability.DEVICE_ADMIN.exclusiveGroup!!
        if (HostRuntime.repository.specialHolder(group) != request.webAppId) {
            return@withContext BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "android.admin is revoked")
        }
        val active = BareboneDeviceAdminReceiver.isActive(context)
        when (request.method) {
            "android.admin.status" -> BridgeOutcome.Ok(buildJsonObject { put("active", active) })
            "android.admin.lockNow" -> lockNow(active)
            else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    private fun lockNow(active: Boolean): BridgeOutcome {
        if (!active) return BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "Device admin app")
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (!AdminSpec.lockAllowed(lastLock, now)) {
                return BridgeOutcome.Err(BridgeErrors.IN_USE, "The phone was locked less than 30 seconds ago")
            }
            lastLock = now
        }
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
            ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Device admin is not available on this phone")
        return try {
            dpm.lockNow()
            BridgeOutcome.Ok(buildJsonObject { put("locked", true) })
        } catch (e: SecurityException) {
            BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "Device admin app")
        }
    }
}
