package app.barebone.ui.workspace

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.barebone.BareboneApp
import app.barebone.bridge.BridgeService
import app.barebone.catalog.Capability
import app.barebone.permissions.AndroidAsk
import app.barebone.ui.consent.ConsentActivity
import app.barebone.ui.develop.OpenerReturn
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.theme.AppBareboneTheme
import app.barebone.ui.theme.applyBareboneChrome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WorkspaceLaunchActivity : ComponentActivity() {
    private val way = OpenerReturn(this)
    private val androidAsk = AndroidAsk(this) { continueLaunch() }
    private var caps: List<Capability> = emptyList()
    private var webAppId: String? = null
    private var message by mutableStateOf("Opening…")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyBareboneChrome(BareboneApp.instance.configStore.config.value)
        val slug = intent.getStringExtra(EXTRA_SLUG) ?: run { finish(); return }
        setContent {
            AppBareboneTheme {
                Scaffold { pad ->
                    Column(
                        Modifier.padding(pad).padding(16.dp).fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(message, style = MaterialTheme.typography.bodyLarge)
                        TextButton(onClick = { finish() }) { Text("Close") }
                    }
                }
            }
        }
        lifecycleScope.launch {
            val store = BareboneApp.instance.myApps
            val repo = BareboneApp.instance.repository
            val installed = withContext(Dispatchers.IO) {
                if (!store.hasProject(slug)) {
                    Result.failure(IllegalStateException("Local app $slug has no manifest.json"))
                } else {
                    runCatching { repo.ensureWorkspaceApp(slug) }
                }
            }.getOrElse { err ->
                message = err.message ?: "Could not open this app."
                return@launch
            }
            val pending = withContext(Dispatchers.IO) {
                repo.ungrantedCapabilities(installed.id, installed.requiredCapabilities)
            }
            if (pending.isNotEmpty()) {
                val existingGrants = withContext(Dispatchers.IO) { repo.grantsForApp(installed.id) }
                startActivity(
                    ConsentActivity.workspaceIntent(
                        this@WorkspaceLaunchActivity,
                        slug,
                        installed.name,
                        installed.startUrl,
                        installed.origin,
                        installed.manifestUrl,
                        pending,
                        newCapsOnly = existingGrants.isNotEmpty(),
                    ).putExtra(WebViewHostActivity.EXTRA_RETURN_TO, intent.getStringExtra(WebViewHostActivity.EXTRA_RETURN_TO)),
                )
                way.handOver()
                finish()
                return@launch
            }
            webAppId = installed.id
            caps = withContext(Dispatchers.IO) { repo.grantedCapabilities(installed.id) }
            if (!store.projectDir(slug).canRead()) {
                message = "App files are not readable."
                return@launch
            }
            continueLaunch()
        }
    }

    override fun finish() {
        way.closing()
        super.finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        way.destroyed()
    }

    private fun continueLaunch() {
        if (isFinishing) return
        if (androidAsk.next(caps)) return
        val id = webAppId ?: run {
            message = "Install did not finish."
            return
        }
        val slug = intent.getStringExtra(EXTRA_SLUG)
        if (slug == null || !BareboneApp.instance.myApps.hasProject(slug)) {
            message = "App files are not on disk yet. Apply apps.create first."
            return
        }
        BridgeService.start(this)
        lifecycleScope.launch {
            val repo = BareboneApp.instance.repository
            withContext(Dispatchers.IO) { repo.touchWorkspaceOpened(id) }
            startActivity(
                WebViewHostActivity.intent(this@WorkspaceLaunchActivity, id, returnTo = this@WorkspaceLaunchActivity.intent.getStringExtra(WebViewHostActivity.EXTRA_RETURN_TO)),
            )
            way.opened()
            finish()
        }
    }

    companion object {
        const val EXTRA_SLUG = "slug"

        /** [returnTo] is the web app that Back from the opened app leads to; without it Back goes home. */
        fun intent(context: Context, slug: String, returnTo: String? = null): Intent =
            Intent(context, WorkspaceLaunchActivity::class.java).putExtra(EXTRA_SLUG, slug)
                .putExtra(WebViewHostActivity.EXTRA_RETURN_TO, returnTo)
    }
}
