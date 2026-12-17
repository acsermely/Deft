package app.barebone.ui.setup

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.barebone.ui.home.NativeDrawer
import app.barebone.ui.theme.AppBareboneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope

/**
 * Setup: make Barebone the home app, then the default browser, then see which Android apps still take web links
 * themselves. The home screen opens it each time the user opens Barebone while another app is the home app
 * ([OpenTracker]); the dashboard opens it on demand. Done or Not now closes it.
 *
 * Barebone routes a web link to an installed site, else to the fallback browser, but only links that reach it: a native
 * app that claims a domain gets that domain's links first, so the last step lists those apps with a button to their
 * "Open by default" page.
 *
 * Other access is asked the first time an app needs it, so this screen does not explain it up front.
 */
class SetupActivity : ComponentActivity() {
    private val roleRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }
    private val state = MutableStateFlow(State())

    private data class State(
        val home: Boolean = false,
        val browser: Boolean = false,
        val browserAvailable: Boolean = false,
        val claimers: List<LinkClaimers.Claimer> = emptyList(),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NativeDrawer.warm(this)
        // The app list loads in the background on a cold start; list the link claimers once it arrives.
        lifecycleScope.launch { NativeDrawer.apps.collect { refresh() } }
        setContent { AppBareboneTheme { Screen() } }
    }

    // Settings fallbacks and the "Open by default" pages have no result to wait for, so coming back is when to check.
    override fun onResume() {
        super.onResume()
        refresh()
    }

    @Composable
    private fun Screen() {
        val s by state.collectAsState()
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Set up Barebone", style = MaterialTheme.typography.headlineSmall)

            Text("Home app", style = MaterialTheme.typography.titleMedium)
            if (s.home) {
                Text("Barebone is your home app.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text("Make Barebone your home app. Your other apps stay in the app list.")
                Button(onClick = { requestHome() }) { Text("Set as home app") }
            }

            Text("Browser", style = MaterialTheme.typography.titleMedium)
            when {
                s.browser -> Text(
                    "Barebone is your default browser: web links open in the site you installed, else in your browser.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                s.browserAvailable -> {
                    Text("Make Barebone the default browser so web links can open in the sites you installed. Links for other sites go on to your browser.")
                    Button(onClick = { requestBrowser() }) { Text("Set as default browser") }
                }
                else -> OutlinedButton(onClick = { startSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) }) {
                    Text("Open default apps")
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Text("Apps that open web links", style = MaterialTheme.typography.titleMedium)
                if (s.claimers.isEmpty()) {
                    Text("No installed app opens web links itself.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text("These apps open links for their sites before Barebone sees them. Turn that off under Open by default to use the installed site instead.")
                    for (c in s.claimers) Claimer(c)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { finish() }) { Text(if (s.home) "Done" else "Not now") }
            }
        }
    }

    @Composable
    private fun Claimer(c: LinkClaimers.Claimer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.label, style = MaterialTheme.typography.bodyLarge)
                Text(c.domains.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                TextButton(onClick = { runCatching { startActivity(LinkClaimers.openByDefaultIntent(c.packageName)) } }) {
                    Text("Open by default")
                }
            }
        }
    }

    private fun refresh() {
        val roles = getSystemService(RoleManager::class.java)
        val apps = NativeDrawer.apps.value.associate { it.packageName to it.label }
        lifecycleScope.launch {
            val claimers = kotlinx.coroutines.withContext(Dispatchers.IO) { LinkClaimers.find(this@SetupActivity, apps) }
            state.value = State(
                home = isDefaultHome(this@SetupActivity),
                browser = roles?.isRoleHeld(RoleManager.ROLE_BROWSER) == true,
                browserAvailable = roles?.isRoleAvailable(RoleManager.ROLE_BROWSER) == true,
                claimers = claimers,
            )
        }
    }

    private fun requestHome() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles == null || !roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
            startSettings(Settings.ACTION_HOME_SETTINGS)
            return
        }
        if (!roles.isRoleHeld(RoleManager.ROLE_HOME)) roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))
    }

    /**
     * DEVICE-UNCHECKED (setup-browser): check that the system sheet offers Barebone, that choosing it marks the step done
     * on return, and that a link from another app then reaches Barebone's link routing.
     */
    private fun requestBrowser() {
        val roles = getSystemService(RoleManager::class.java) ?: return
        if (!roles.isRoleHeld(RoleManager.ROLE_BROWSER)) roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
    }

    private fun startSettings(action: String) {
        runCatching { startActivity(Intent(action)) }
    }

    companion object {
        /** False once Barebone is the home app, however it got there (this screen, Settings, the Home chooser). */
        fun needed(context: Context): Boolean = !isDefaultHome(context)

        private fun isDefaultHome(context: Context): Boolean {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == context.packageName
        }
    }
}
