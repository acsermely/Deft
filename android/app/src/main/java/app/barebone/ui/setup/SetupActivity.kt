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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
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
 * Setup, one step at a time ([SetupSteps]): make Barebone the home app, then the default browser, then see which
 * Android apps still take web links themselves. The home screen opens it each time the user opens Barebone while
 * another app is the home app ([OpenTracker]); the dashboard opens it on demand. It stays open until Done, Not now
 * or Back: after each role prompt it moves on to the next step.
 *
 * It runs in its own task (singleTask with its own affinity in the manifest). In the home task it sat above the
 * singleTask [app.barebone.ui.home.HomeActivity], so the home intent Android sends once Barebone becomes the home
 * app cleared it, and the user was left on home with the other steps undone. Now that intent only covers it, and
 * the home screen brings it back while [SetupFlow] says a role prompt just returned.
 *
 * Barebone routes a web link to an installed site, else to the fallback browser, but only links that reach it: a native
 * app that claims a domain gets that domain's links first, so the last step lists those apps with a button to their
 * "Open by default" page.
 *
 * Other access is asked the first time an app needs it, so this screen does not explain it up front.
 */
class SetupActivity : ComponentActivity() {
    private val roleRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SetupFlow.resultArrived(this)
        refresh()
    }
    private val state = MutableStateFlow(State())
    private val skipped = MutableStateFlow<Set<SetupSteps.Step>>(emptySet())

    private data class State(
        val loaded: Boolean = false,
        val home: Boolean = false,
        val browser: Boolean = false,
        val browserAvailable: Boolean = false,
        val claimers: List<LinkClaimers.Claimer> = emptyList(),
    ) {
        val status get() = SetupSteps.Status(home, browser, browserAvailable, Build.VERSION.SDK_INT >= Build.VERSION_CODES.S, claimers.size)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getStringArrayList(STATE_SKIPPED)?.let { names ->
            skipped.value = names.mapNotNull { n -> SetupSteps.Step.entries.firstOrNull { it.name == n } }.toSet()
        }
        NativeDrawer.warm(this)
        // The app list loads in the background on a cold start; list the link claimers once it arrives.
        lifecycleScope.launch { NativeDrawer.apps.collect { refresh() } }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
        setContent { AppBareboneTheme { Screen() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_SKIPPED, ArrayList(skipped.value.map { it.name }))
    }

    // Brought back by the home screen or the dashboard: the roles may have changed meanwhile.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        refresh()
    }

    // Settings fallbacks and the "Open by default" pages have no result to wait for, so coming back is when to check.
    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun close() {
        SetupFlow.disarm(this)
        finish()
    }

    @Composable
    private fun Screen() {
        val s by state.collectAsState()
        val skip by skipped.collectAsState()
        val status = s.status
        val current = if (s.loaded) SetupSteps.current(status, skip) else null
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Set up Barebone", style = MaterialTheme.typography.headlineSmall)
            if (!s.loaded) return@Column
            for (step in SetupSteps.visible(status)) {
                StepCard(step, s, done = SetupSteps.done(step, status), isCurrent = step == current, skippedStep = step in skip)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (current == null) {
                    Button(onClick = { close() }) { Text("Done") }
                } else {
                    TextButton(onClick = { close() }) { Text("Not now") }
                }
            }
        }
    }

    @Composable
    private fun StepCard(step: SetupSteps.Step, s: State, done: Boolean, isCurrent: Boolean, skippedStep: Boolean) {
        val title = when (step) {
            SetupSteps.Step.HOME -> "Home app"
            SetupSteps.Step.BROWSER -> "Browser"
            SetupSteps.Step.LINKS -> "Apps that open web links"
        }
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (done) {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = "Done", tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isCurrent || done) MaterialTheme.colorScheme.onSurface else muted,
                )
            }
            when {
                done -> Text(doneText(step), color = muted)
                isCurrent -> {
                    StepBody(step, s)
                    // The link step has nothing to hold, so moving on is the user's call.
                    TextButton(onClick = { skipped.value = skipped.value + step }) {
                        Text(if (step == SetupSteps.Step.LINKS || (step == SetupSteps.Step.BROWSER && !s.browserAvailable)) "Next" else "Skip")
                    }
                }
                skippedStep -> {
                    Text("Skipped.", color = muted)
                    OutlinedButton(onClick = { skipped.value = skipped.value - step }) { Text("Do this step") }
                }
                else -> Unit
            }
        }
    }

    private fun doneText(step: SetupSteps.Step): String = when (step) {
        SetupSteps.Step.HOME -> "Barebone is your home app."
        SetupSteps.Step.BROWSER -> "Barebone is your default browser: web links open in the site you installed, else in your browser."
        SetupSteps.Step.LINKS -> "No installed app opens web links itself."
    }

    @Composable
    private fun StepBody(step: SetupSteps.Step, s: State) {
        when (step) {
            SetupSteps.Step.HOME -> {
                Text("Make Barebone your home app. Your other apps stay in the app list.")
                Button(onClick = { requestHome() }) { Text("Set as home app") }
            }
            SetupSteps.Step.BROWSER -> if (s.browserAvailable) {
                Text("Make Barebone the default browser so web links can open in the sites you installed. Links for other sites go on to your browser.")
                Button(onClick = { requestBrowser() }) { Text("Set as default browser") }
            } else {
                Text("Pick Barebone as the browser in Android's default apps so web links can open in the sites you installed.")
                OutlinedButton(onClick = { startSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) }) { Text("Open default apps") }
            }
            SetupSteps.Step.LINKS -> {
                Text("These apps open links for their sites before Barebone sees them. Turn that off under Open by default to use the installed site instead.")
                for (c in s.claimers) Claimer(c)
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
                loaded = true,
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
        if (!roles.isRoleHeld(RoleManager.ROLE_HOME)) {
            SetupFlow.arm(this)
            roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))
        }
    }

    /**
     * DEVICE-UNCHECKED (setup-browser): check that the system sheet offers Barebone, that choosing it marks the step done
     * on return, and that a link from another app then reaches Barebone's link routing.
     */
    private fun requestBrowser() {
        val roles = getSystemService(RoleManager::class.java) ?: return
        if (!roles.isRoleHeld(RoleManager.ROLE_BROWSER)) {
            SetupFlow.arm(this)
            roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
        }
    }

    private fun startSettings(action: String) {
        runCatching { startActivity(Intent(action)) }
    }

    companion object {
        private const val STATE_SKIPPED = "skipped"

        /** Opens setup in its own task, or brings it back with its steps as they were. */
        fun intent(context: Context): Intent =
            Intent(context, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** False once Barebone is the home app, however it got there (this screen, Settings, the Home chooser). */
        fun needed(context: Context): Boolean = !isDefaultHome(context)

        private fun isDefaultHome(context: Context): Boolean {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == context.packageName
        }
    }
}
