package app.barebone.bridge.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.util.Log
import app.barebone.admin.BareboneDeviceAdminReceiver
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.gen.AdminCatalog
import app.barebone.bridge.modules.AdminModule
import app.barebone.catalog.Capability
import app.barebone.special.SystemAccess

/** The `admin` bridge module group. */
class AdminProvider : BridgeModuleProvider {
    override val group = "admin"

    override val catalog = AdminCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.admin" to AdminModule(host),
    )

    override val argSchemas = mapOf(
        // No arguments.
        "android.admin.lockNow" to ArgSchema(),
        "android.admin.status" to ArgSchema(),
    )

    // --- hand-written ---
    override fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? =
        if (access == SystemAccess.DEVICE_ADMIN) BareboneDeviceAdminReceiver.isActive(context) else null

    override fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? =
        if (access != SystemAccess.DEVICE_ADMIN) null
        else Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, BareboneDeviceAdminReceiver.component(context))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Barebone only uses this to lock the screen for the one app you chose. It cannot erase the phone or change your screen lock.",
            )

    /**
     * `android.admin` has no component to switch: the receiver must stay enabled for Android's activation screen, so
     * with no holder the device admin goes off.
     */
    override suspend fun onRoleSync(context: Context, held: Set<String>) {
        val group = Capability.DEVICE_ADMIN.exclusiveGroup ?: return
        if (HostRuntime.repository.specialHolder(group) == null && BareboneDeviceAdminReceiver.isActive(context)) {
            runCatching {
                context.getSystemService(DevicePolicyManager::class.java)
                    ?.removeActiveAdmin(BareboneDeviceAdminReceiver.component(context))
            }.onFailure { Log.w("AdminProvider", "device admin not removed", it) }
        }
    }
}
