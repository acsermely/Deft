package app.barebone.ui.install

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.barebone.BareboneApp
import app.barebone.catalog.Capability
import app.barebone.ui.OverlayGuard
import app.barebone.ui.develop.LauncherDevelop
import app.barebone.ui.theme.AppBareboneTheme
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import app.barebone.workspace.AppBundle
import app.barebone.workspace.WorkspaceDirs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The sheet for a `.barebone` app file (see [AppBundle]). It opens from a file manager or another app's share sheet
 * (ACTION_VIEW on a content URI, see the manifest) and from Settings' "Install from file" ([BundlePickActivity]).
 *
 * The file is unsigned, so the sheet says to install it only from someone you trust, and lists what it asks for. It
 * grants nothing: the app asks for each capability the way an agent-made app does. Replace keeps the old app's origin,
 * saved data and grants, so the new version gets them; the sheet says so, because that is what the person agrees to.
 *
 * DEVICE-UNCHECKED (bundle-open): open a .barebone file from the Files app and from a LocalSend share. Check the sheet
 * appears in both, and that a file with an unknown extension (reported as application/octet-stream) reaches it.
 * DEVICE-UNCHECKED (bundle-replace): install an app, change it, export it and install again with Replace. Its saved
 * data and permissions must still be there, and an open window of it must reload.
 */
class BundleActivity : ComponentActivity() {
    companion object {
        /**
         * An explicit launch for [uri] with a read grant on it. The grant travels in the ClipData too, so the file still
         * opens when the sender passed only a grant and no permission of its own.
         */
        fun intent(context: Context, uri: Uri): Intent = Intent(context, BundleActivity::class.java)
            .setData(uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { clipData = ClipData.newRawUri("", uri) }
    }

    internal sealed interface State {
        data object Loading : State
        data object Working : State
        /**
         * [installed] is the name of the app that already has this [slug], null when none does. It is that app's own
         * name, not the file's: a file can carry any name, and Replace hands it the installed app's data.
         */
        data class Ready(val name: String, val slug: String, val caps: List<Pair<Capability, String>>, val installed: String?) : State
        data class Error(val text: String) : State
        /** Installed and the app is opening; the sheet closes. */
        data object Done : State
    }

    private val model: BundleModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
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
                        when (val s = model.state) {
                            State.Loading -> {
                                Text("Opening app file", style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = { finish() }) { Text("Cancel") }
                                }
                            }
                            State.Working -> {
                                Text("Installing…", style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            is State.Ready -> ReadyContent(s)
                            is State.Error -> {
                                Text("Can't open this file", style = MaterialTheme.typography.titleMedium)
                                Text(s.text, style = MaterialTheme.typography.bodyMedium)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    Button(onClick = { finish() }) { Text("Close") }
                                }
                            }
                            State.Done -> LaunchedEffect(Unit) { finish() }
                        }
                    }
                }
            }
        }
        val uri = intent?.data
        if (uri == null) model.fail("No file was given.") else model.load(applicationContext, uri)
    }

    @Composable
    private fun ReadyContent(s: State.Ready) {
        Text("Install ${s.name}?", style = MaterialTheme.typography.titleMedium)
        Text("This file is not signed. Install it only if you trust who sent it.", style = MaterialTheme.typography.bodyMedium)
        if (s.caps.isNotEmpty()) {
            Text("It asks for", style = MaterialTheme.typography.labelLarge)
            s.caps.forEach { (cap, reason) ->
                Column {
                    Text(cap.title, style = MaterialTheme.typography.bodyMedium)
                    if (reason.isNotBlank()) Text(reason, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            Text("It asks for nothing.", style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Installing grants nothing. The app asks for each permission when it first needs it.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (s.installed != null) {
            Text(
                "You already have “${s.installed}” under the same id (${s.slug}). Replace puts this file in its place and " +
                    "gives it that app's saved data and permissions. Keep both installs a separate copy with neither.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { finish() }) { Text("Cancel") }
                TextButton(onClick = { model.install(applicationContext, keepBoth = true) }) { Text("Keep both") }
                Button(onClick = { model.install(applicationContext, replace = true) }) { Text("Replace") }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { finish() }) { Text("Cancel") }
                Button(onClick = { model.install(applicationContext) }) { Text("Install") }
            }
        }
    }

    /**
     * Holds the unpacked folder from the moment it is read until Install, Replace or Keep both places it. Any other end
     * (Cancel, Back, an error) deletes it. It outlives a rotation, so a recreated activity does not reread the file.
     */
    internal class BundleModel : ViewModel() {
        var state by mutableStateOf<State>(State.Loading)
        private var staged: File? = null
        private var bundle: AppBundle.Unpacked? = null
        private var started = false

        fun fail(text: String) {
            state = State.Error(text)
        }

        fun load(context: Context, uri: Uri) {
            if (started) return
            started = true
            val app = context.applicationContext
            viewModelScope.launch {
                state = try {
                    withContext(Dispatchers.IO) { inspect(app, uri) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    State.Error(e.message?.takeIf { it.isNotBlank() } ?: "This is not a Barebone app file.")
                }
            }
        }

        /** Unpacks [uri] into a hidden folder in the workspace (the same volume, so placing it is a rename). */
        private fun inspect(app: Context, uri: Uri): State {
            val root = WorkspaceDirs.localRoot(app).apply { mkdirs() }
            val into = File(root, WorkspaceDirs.IMPORT_PREFIX + "bundle-" + System.nanoTime())
            staged = into
            val input = app.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Barebone can't open this file.")
            val unpacked = input.use { AppBundle.read(it, app.cacheDir, into) }
            bundle = unpacked
            return State.Ready(
                name = unpacked.name,
                slug = unpacked.slug,
                caps = unpacked.manifest.capabilities,
                installed = unpacked.slug.takeIf { File(root, it).exists() }?.let { slug ->
                    runCatching { BareboneApp.instance.myApps.readManifest(slug).name }.getOrDefault(slug)
                },
            )
        }

        /** Places the bundle (replacing it, or keeping both, as asked), then opens the app. */
        fun install(context: Context, replace: Boolean = false, keepBoth: Boolean = false) {
            val ready = state as? State.Ready ?: return
            val folder = staged ?: return
            val app = context.applicationContext
            state = State.Working
            viewModelScope.launch {
                state = try {
                    val slug = withContext(Dispatchers.IO) {
                        val root = WorkspaceDirs.localRoot(app)
                        val slug = if (keepBoth) AppBundle.keepBothSlug(ready.slug) { File(root, it).exists() } else ready.slug
                        AppBundle.place(folder, root, slug, replace = replace && ready.installed != null)
                        staged = null
                        // What an agent's apply does after it writes files: the app's row is made or updated,
                        // and an open window of the app reloads.
                        LauncherDevelop(app).afterApply(slug, manifestChanged = true)
                        slug
                    }
                    app.startActivity(WorkspaceLaunchActivity.intent(app, slug).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    State.Done
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    State.Error(e.message?.takeIf { it.isNotBlank() } ?: "The app could not be installed.")
                }
            }
        }

        override fun onCleared() {
            staged?.deleteRecursively()
        }
    }
}
