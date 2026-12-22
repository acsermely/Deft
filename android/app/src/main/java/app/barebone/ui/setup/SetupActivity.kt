package app.barebone.ui.setup

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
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
import androidx.lifecycle.lifecycleScope
import app.barebone.BareboneApp
import app.barebone.ui.consent.ConsentActivity
import app.barebone.ui.home.AgentLink
import app.barebone.ui.theme.AppBareboneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Setup, one step at a time ([SetupSteps]): make Barebone the home app, then the default browser, then build the first
 * app with the Agent. The Store and the Agent are added in the background meanwhile ([StarterApps]). The home screen opens it each time the user opens Barebone while
 * another app is the home app ([OpenTracker]); the dashboard opens it on demand. It stays open until Done, Not now
 * or Back: after each role prompt it moves on to the next step.
 *
 * It runs in its own task (singleTask with its own affinity in the manifest). In the home task it sat above the
 * singleTask [app.barebone.ui.home.HomeActivity], so the home intent Android sends once Barebone becomes the home
 * app cleared it, and the user was left on home with the other steps undone. Now that intent only covers it, and
 * the home screen brings it back while [SetupFlow] says a role prompt just returned.
 *
 * There is no step for native apps that open web links themselves: Android gives a link to such an app first, and
 * only the rest reach Barebone, which routes each to an installed site, else to the fallback browser. Native first
 * is the intended order, so nothing needs changing there.
 *
 * Other access is asked the first time an app needs it, so this screen does not explain it up front.
 */
class SetupActivity : ComponentActivity() {
    private val roleRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SetupFlow.resultArrived(this)
        refresh()
    }

    /** Allowed or not, the Agent opens: what was not allowed it asks again when it needs it. */
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { openAgent() }
    private val state = MutableStateFlow(State())
    private val skipped = MutableStateFlow<Set<SetupSteps.Step>>(emptySet())

    private data class State(
        val loaded: Boolean = false,
        val home: Boolean = false,
        val browser: Boolean = false,
        val browserAvailable: Boolean = false,
        val agent: Boolean = false,
    ) {
        val status get() = SetupSteps.Status(home, browser, browserAvailable)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getStringArrayList(STATE_SKIPPED)?.let { names ->
            skipped.value = names.mapNotNull { n -> SetupSteps.Step.entries.firstOrNull { it.name == n } }.toSet()
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
        StarterApps.want(this)
        lifecycleScope.launch { StarterApps.status.collect { refresh() } }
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

    // The Default apps settings fallback has no result to wait for, so coming back is when to check.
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
        val current = SetupSteps.current(status, skip)
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Set up Barebone", style = MaterialTheme.typography.headlineSmall)
            if (!s.loaded) return@Column
            for (step in SetupSteps.visible()) {
                StepCard(step, s, done = SetupSteps.done(step, status), isCurrent = step == current, skippedStep = step in skip)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { close() }) { Text(if (current == SetupSteps.Step.BUILD) "Done" else "Not now") }
            }
        }
    }

    @Composable
    private fun StepCard(step: SetupSteps.Step, s: State, done: Boolean, isCurrent: Boolean, skippedStep: Boolean) {
        val title = when (step) {
            SetupSteps.Step.HOME -> "Home app"
            SetupSteps.Step.BROWSER -> "Browser"
            SetupSteps.Step.BUILD -> "Your first app"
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
                    // Without the browser role there is nothing to read back, so moving on is the user's call.
                    // The last step has nothing after it to skip to; Done closes setup.
                    if (step != SetupSteps.Step.BUILD) {
                        TextButton(onClick = { skipped.value = skipped.value + step }) {
                            Text(if (step == SetupSteps.Step.BROWSER && !s.browserAvailable) "Next" else "Skip")
                        }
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
        SetupSteps.Step.BUILD -> ""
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
            SetupSteps.Step.BUILD -> {
                val adding by StarterApps.status.collectAsState()
                Text("Describe an app and the Agent makes it, right on this phone. Barebone comes with the Agent and with the Store, which has more apps to add.")
                when {
                    // Removed by the user, so not coming by itself: the button leads to the Store or the install sheet.
                    s.agent || AgentLink.ORIGIN !in StarterApps.pending(this) ->
                        Button(onClick = { build() }) { Text("Build your first app") }
                    adding == StarterApps.Status.FAILED -> {
                        Text("Could not get the Agent. Check the internet connection.", color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = { StarterApps.resume(this) }) { Text("Try again") }
                    }
                    else -> Button(onClick = {}, enabled = false) { Text("Getting the Agent…") }
                }
            }
        }
    }

    private fun refresh() {
        val roles = getSystemService(RoleManager::class.java)
        state.value = State(
            loaded = true,
            home = isDefaultHome(this),
            browser = roles?.isRoleHeld(RoleManager.ROLE_BROWSER) == true,
            browserAvailable = roles?.isRoleAvailable(RoleManager.ROLE_BROWSER) == true,
            agent = state.value.agent,
        )
        lifecycleScope.launch {
            val agent = withContext(Dispatchers.IO) {
                runCatching { BareboneApp.instance.repository.byOrigin(AgentLink.ORIGIN) != null }.getOrDefault(false)
            }
            state.value = state.value.copy(agent = agent)
        }
    }

    /**
     * One consent sheet for what building needs, then the Agent with the cursor in its message box.
     * DEVICE-UNCHECKED (setup-build): tap Build your first app: one sheet lists building apps, sign-in, keys, running on,
     * notifications and all files; Allow asks Android for notifications and opens its All files access page, then the
     * Agent opens on its sign-in and neither signing
     * in nor building asks for any of them again. Not now opens the Agent too, and it asks when it needs one.
     */
    private fun build() {
        lifecycleScope.launch {
            val ask = withContext(Dispatchers.IO) {
                runCatching {
                    val repo = BareboneApp.instance.repository
                    val agent = repo.byOrigin(AgentLink.ORIGIN) ?: return@runCatching null
                    val granted = repo.grantedCapabilities(agent.id)
                    val missing = agent.requiredCapabilities.filter { it.id in SetupSteps.BUILD_CAPABILITIES && it !in granted }
                    ConsentActivity.pointOfUseIntent(this@SetupActivity, agent, missing, java.util.UUID.randomUUID().toString())
                }.getOrNull()
            }
            if (ask != null) consent.launch(ask) else openAgent()
        }
    }

    private fun openAgent() {
        lifecycleScope.launch {
            AgentLink.open(this@SetupActivity, BareboneApp.instance.repository, AgentLink.ASK)
            close()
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

        /**
         * The role, not PackageManager.resolveActivity: Android hides a launcher this app has no `<queries>` match for (the
         * Pixel's has no app icon), and then the home intent resolves to Barebone itself and setup never showed.
         */
        private fun isDefaultHome(context: Context): Boolean =
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
    }
}
