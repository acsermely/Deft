package app.barebone.ui.install

import android.content.Context
import android.os.Bundle
import android.view.Window
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.barebone.BuildConfig
import app.barebone.BareboneApp
import app.barebone.registry.InstallGate
import app.barebone.registry.WebsiteApps
import app.barebone.catalog.Capability
import app.barebone.ui.host.WebViewHostActivity
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.remember
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.barebone.ui.OverlayGuard
import app.barebone.ui.theme.AppBareboneTheme
import app.barebone.workspace.InstallLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The sheet for `https://deft.fyi/i#src=<url>`, `barebone://install?src=<url>`, `web+barebone:install?src=<url>`, a plain
 * https address, or no address at all (the launcher's "Add website": a field to type one). The site installs as a
 * website ([WebsiteApps]): its W3C manifest (or page title and icon) is read and it runs from its own origin.
 */
class InstallActivity : ComponentActivity() {
    internal class Cap(val title: String, val reason: String)

    internal class SiteOffer(
        val offer: WebsiteApps.Offer,
        val icon: ImageBitmap?,
        val host: String,
        val caps: List<Cap>,
    )

    internal sealed interface State {
        /** No address came with the intent: ask for one. */
        data object AskUrl : State
        data object Loading : State

        data class WebsiteReady(val site: SiteOffer) : State
        data class WebsiteDone(val appId: String) : State
        data class Error(val text: String) : State

        /** This build cannot install the app (it declares a capability the catalog lacks); [text] says which. */
        data class Refused(val text: String) : State
    }

    /** Holds the install across configuration changes, so a rotation neither refetches nor cancels it. */
    private val model: InstallModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // The sheet draws its own heading; the dialog theme would add a window title ("Barebone") above it.
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        setContent {
            AppBareboneTheme {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                    Column(
                        Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val s = model.state
                        LaunchedEffect(s) {
                            // A recreated activity runs this again for the same Done; the model hands the launch out once.
                            if (s is State.WebsiteDone && model.claimLaunch()) {
                                startActivity(WebViewHostActivity.intent(this@InstallActivity, s.appId))
                                finish()
                            }
                        }
                        when (s) {
                            State.AskUrl -> AskUrlContent()
                            is State.WebsiteReady -> WebsiteOfferContent(s.site)
                            is State.WebsiteDone -> {
                                Text("Installing…", style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            State.Loading -> {
                                Text("Add a website", style = MaterialTheme.typography.titleMedium)
                                Text("Checking the site…", style = MaterialTheme.typography.bodyMedium)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = { finish() }) { Text("Cancel") }
                                }
                            }
                            is State.Error -> {
                                Text("Can't install this app", style = MaterialTheme.typography.titleMedium)
                                Text(s.text, style = MaterialTheme.typography.bodyMedium)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    Button(onClick = { finish() }) { Text("Close") }
                                }
                            }
                            is State.Refused -> InstallRefusedContent(s.text) { finish() }
                        }
                    }
                }
            }
        }
        val link = intent?.dataString.orEmpty()
        if (link.isBlank()) model.askUrl() else model.start(applicationContext, link)
    }

    @androidx.compose.runtime.Composable
    private fun AskUrlContent() {
        var text by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        Text("Add a website", style = MaterialTheme.typography.titleMedium)
        Text("Any https site installs as an app. It runs from its own address, with its own storage.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; error = null },
            singleLine = true,
            label = { Text("Web address") },
            placeholder = { Text("example.com") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { error = submitUrl(text) }),
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { finish() }) { Text("Cancel") }
            Button(onClick = { error = submitUrl(text) }) { Text("Continue") }
        }
    }

    /** Null when the install started, else what is wrong with the address. */
    private fun submitUrl(text: String): String? {
        val url = runCatching { InstallLink.websiteInput(text) }.getOrElse { return it.message ?: "not a web address" }
        model.restart(applicationContext, url)
        return null
    }

    @androidx.compose.runtime.Composable
    private fun WebsiteOfferContent(o: SiteOffer) {
        val app = o.offer.app
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            o.icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(48.dp)) }
            Column {
                Text(app.name, style = MaterialTheme.typography.titleMedium)
                Text("From ${o.host}", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(if (app.manifestUrl != null) "Web app" else "Website (no web app manifest)", style = MaterialTheme.typography.bodyMedium)
        if (o.caps.isNotEmpty()) {
            Text("Wants to use", style = MaterialTheme.typography.labelLarge)
            o.caps.forEach {
                Column {
                    Text(it.title, style = MaterialTheme.typography.bodyMedium)
                    if (it.reason.isNotBlank()) Text(it.reason, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text("Installing grants nothing. Barebone asks before the site gets any permission.", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { finish() }) { Text("Cancel") }
            Button(onClick = { model.installWebsite(applicationContext) }) { Text("Install") }
        }
    }

    /**
     * The whole install. It runs in [viewModelScope], not the activity's scope, so rotating the phone neither
     * refetches nor cancels it; a recreated activity reads the same [state]. Closing the sheet cancels it.
     */
    // Public: the default ViewModelProvider factory creates it by reflection, which a private class blocks.
    internal class InstallModel : ViewModel() {
        var state by mutableStateOf<State>(State.Loading)
        private var started = false
        private var launched = false

        /** True the first time it is asked, so the finished app opens once however often the activity is recreated. */
        fun claimLaunch(): Boolean {
            if (launched) return false
            launched = true
            return true
        }

        fun askUrl() {
            if (!started) state = State.AskUrl
        }

        /** The address typed in [State.AskUrl]. */
        fun restart(context: Context, link: String) {
            if (state != State.AskUrl) return
            started = false
            state = State.Loading
            start(context, link)
        }

        fun start(context: Context, link: String) {
            if (started) return
            started = true
            // The model outlives the activity; never keep the activity's context in it.
            val app = context.applicationContext
            viewModelScope.launch {
                state = try {
                    withContext(Dispatchers.IO) {
                        State.WebsiteReady(loadWebsite(InstallLink.source(link, allowLocalHttp = BuildConfig.DEBUG)))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InstallGate.InstallRefusedException) {
                    State.Refused(e.message.orEmpty())
                } catch (e: InstallGate.BadReasonsException) {
                    State.Refused(e.message.orEmpty())
                } catch (e: Exception) {
                    State.Error(describeInstallError(e))
                }
            }
        }

        private var website: WebsiteApps.Offer? = null

        private fun loadWebsite(address: String): SiteOffer {
            // Debug builds may install from the emulator host or the dev machine over http; release builds never.
            val offer = WebsiteApps.inspect(address, allowLocalHttp = BuildConfig.DEBUG)
            if (offer.unknownCaps.isNotEmpty()) throw InstallGate.InstallRefusedException(offer.app.name, offer.unknownCaps)
            if (offer.badReasons.isNotEmpty()) throw InstallGate.BadReasonsException(offer.app.name, offer.badReasons)
            website = offer
            val caps = offer.app.barebone?.capabilities.orEmpty().mapNotNull { d ->
                Capability.fromId(d.id)?.let { Cap(it.title, d.reason) }
            }
            val icon = offer.icon?.let { app.barebone.registry.SiteIcon.decode(it)?.asImageBitmap() }
            return SiteOffer(offer, icon, offer.app.origin.substringAfter("://"), caps)
        }

        fun installWebsite(context: Context) {
            val offer = website ?: return
            if (state !is State.WebsiteReady) return
            val app = context.applicationContext
            state = State.Loading
            viewModelScope.launch {
                state = try {
                    State.WebsiteDone(WebsiteApps.install(app, BareboneApp.instance.repository, offer))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    State.Error(describeInstallError(e))
                }
            }
        }

    }
}

private fun describeInstallError(e: Exception): String {
    val msg = e.message.orEmpty()
    return when {
        msg.isBlank() -> "Something went wrong (${e.javaClass.simpleName})."
        else -> msg
    }
}
