package app.barebone.permissions

import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.barebone.catalog.Capability
import app.barebone.special.SpecialAccessFlow
import app.barebone.special.SystemAccess

/**
 * What Android itself asks after the user allowed an app's capabilities: all runtime permissions in one dialog, then
 * the default SMS and phone roles, and last the All files access switch, which Android only has in Settings. Each is asked once per screen; a no leaves the launcher's grant in place. Create it
 * as a property of [activity]: result launchers must exist before it starts. [answered] runs after each answer and
 * calls [next] again.
 */
class AndroidAsk(private val activity: ComponentActivity, answered: () -> Unit) {
    private var askedRuntime = false
    private var askedSmsRole = false
    private var askedDialerRole = false
    private var askedAllFiles = false
    private val permissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answered() }
    private val role = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { answered() }

    /** Shows the next question [capabilities] need. False when nothing is left to ask. */
    fun next(capabilities: List<Capability>): Boolean {
        val missing = OsPermissionHelper.missingRuntime(activity, capabilities)
        if (missing.isNotEmpty() && !askedRuntime) {
            askedRuntime = true
            permissions.launch(missing.toTypedArray())
            return true
        }
        if (OsPermissionHelper.needsSmsRole(activity, capabilities) && !askedSmsRole) {
            askedSmsRole = true
            OsPermissionHelper.smsRoleIntent(activity)?.let { role.launch(it); return true }
        }
        if (OsPermissionHelper.needsDialerRole(activity, capabilities) && !askedDialerRole) {
            askedDialerRole = true
            OsPermissionHelper.dialerRoleIntent(activity)?.let { role.launch(it); return true }
        }
        // The page returns no result, so going back is the answer either way.
        if (Capability.FILES_ALL in capabilities && !askedAllFiles && !SystemAccess.ALL_FILES.isGranted(activity)) {
            askedAllFiles = true
            val page = SpecialAccessFlow.intents(activity, SystemAccess.ALL_FILES).firstOrNull()
            if (page != null && runCatching { role.launch(page) }.isSuccess) return true
        }
        return false
    }
}
