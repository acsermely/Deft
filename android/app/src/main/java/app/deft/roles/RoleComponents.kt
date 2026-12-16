package app.deft.roles

import app.deft.flavor.FlavorFeatures
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import app.deft.DeftApp
import app.deft.catalog.Capability
import app.deft.data.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// DEVICE-UNCHECKED (extra roles (browser, assistant, wallpaper)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: each role can be granted to one origin and reverted in system settings.
// Remove this note once checked.
/**
 * Keeps the role components ([RoleComponent]) enabled only while a web app holds the
 * matching special grant. Disabling one makes the launcher stop qualifying for the Android role,
 * and Android then gives the role back to its default app. Re-evaluated on every special grant
 * change, uninstall, manifest change and process start, and right after a grant in the sheet
 * (before Android's role request, which needs the component enabled).
 */
object RoleComponents {
    private const val TAG = "RoleComponents"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    suspend fun sync(context: Context, repository: AppRepository) = lock.withLock {
        val groups = RoleComponent.available.mapNotNull { it.cap.exclusiveGroup }.distinct()
        val held = groups.filter { repository.specialHolder(it) != null }.toSet()
        val on = RoleSpec.enabledComponents(held)
        // with no payment holder its AIDs go (before the service is disabled, while Android still
        // knows it), and with no `device.admin` holder the launcher's device admin goes off.
        FlavorFeatures.onRoleSync(context, repository, held)
        app.deft.bridge.BridgeModules.onRoleSync(context, held)
        val pm = context.packageManager
        for (component in RoleComponent.available) {
            val name = ComponentName(context.packageName, component.className)
            val want = if (component in on) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            val now = runCatching { pm.getComponentEnabledSetting(name) }.getOrNull() ?: continue
            // DEFAULT means the manifest value, which is disabled for every role component.
            val effectiveNow = if (now == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            } else {
                now
            }
            if (effectiveNow != want) {
                runCatching { pm.setComponentEnabledSetting(name, want, PackageManager.DONT_KILL_APP) }
                    .onFailure { Log.w(TAG, "${component.name} not updated", it) }
            }
        }
    }

    /**
     * Links the launcher itself opens (a web app's outside link, `intents.open`) must
     * reach a real browser, not come back to the browser-role holder. Adds the role components to
     * a chooser's excluded list.
     */
    fun excludeSelf(context: Context, chooser: Intent): Intent = chooser.putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS,
        RoleComponent.available.map { ComponentName(context.packageName, it.className) }.toTypedArray(),
    )

    /** True when [intent] would open in the launcher itself (it is the default browser). */
    fun resolvesToSelf(context: Context, intent: Intent): Boolean = runCatching {
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName == context.packageName
    }.getOrDefault(false)

    /** Off the caller's thread; never fails the caller. */
    fun syncSoon(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching { sync(app, DeftApp.instance.repository) }
                .onFailure { Log.w(TAG, "sync failed", it) }
        }
    }
}
