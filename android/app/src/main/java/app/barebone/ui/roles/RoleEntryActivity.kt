package app.barebone.ui.roles

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.barebone.assist.AssistLaunch
import app.barebone.roles.RoleComponent
import app.barebone.roles.RoleSpec
import app.barebone.webview.LinkRouting
import kotlinx.coroutines.launch

// DEVICE-UNCHECKED (extra roles (browser, assistant, wallpaper)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: each role can be granted to one origin and reverted in system settings.
// Remove this note once checked.
/**
 * Entry point for the role components. Has no screen; each [RoleComponent] alias in
 * AndroidManifest.xml points here and is enabled only while a web app holds the role's grant.
 *
 * Browser role: the launcher is the default browser, and a tapped http/https link is routed by [LinkRouting]:
 * a native app that claims the host, else the installed site whose scope contains it, else the app holding
 * `android.role.browser` (as `share.viewReceived {type: "url", url, items: []}`), else the fallback browser.
 *
 * Assistant role: on phones that start an activity for the assistant (ACTION_ASSIST) instead of
 * the voice interaction session, this opens the `android.role.assistant` holder the same way ([AssistLaunch]).
 */
class RoleEntryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val component = RoleComponent.forClassName(intent.component?.className)
        when (component) {
            RoleComponent.BROWSER_VIEW -> openLink(intent.dataString)
            RoleComponent.ASSIST_ENTRY -> lifecycleScope.launch {
                AssistLaunch.open(this@RoleEntryActivity, RoleSpec.ASSIST_SOURCE_INTENT)
                finish()
            }
            else -> finish()
        }
    }

    /** Every http/https link that reaches the launcher as the default browser is routed ([LinkRouting]). */
    private fun openLink(url: String?) {
        if (!RoleSpec.validBrowserUrl(url)) {
            Toast.makeText(this, "This link can't be opened here.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        lifecycleScope.launch {
            runCatching { LinkRouting.open(this@RoleEntryActivity, url!!) }
            finish()
        }
    }
}
