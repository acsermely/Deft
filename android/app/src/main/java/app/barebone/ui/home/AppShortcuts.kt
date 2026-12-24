package app.barebone.ui.home

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.barebone.BareboneApp
import app.barebone.data.WebAppEntity
import app.barebone.registry.BareboneManifestParser
import app.barebone.registry.BareboneShortcut
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.workspace.AppTree
import app.barebone.workspace.BundleShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Launcher shortcuts from the app's (merged) manifest. */
object AppShortcuts {
    fun load(context: Context, app: WebAppEntity): List<BareboneShortcut> {
        val base = app.workspaceSlug?.let { BareboneApp.instance.myApps.projectDir(it) } ?: return emptyList()
        val manifest = AppTree(base).manifestFile()
        if (!manifest.isFile) return emptyList()
        return runCatching { BareboneManifestParser.parse(manifest.readText()).shortcuts }.getOrDefault(emptyList())
    }

    /** "./#new" and "/compose" both resolve on the app's own origin. */
    fun absoluteUrl(origin: String, url: String): String = origin.trimEnd('/') + "/" + url.removePrefix("./").removePrefix("/")
}

/**
 * Click opens the item; long-press on a web app shows its shortcuts. Native apps keep a plain
 * click. Wrap the item's content with the returned modifier and call [menu] inside it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberShortcutClick(item: Launchable?, enabled: Boolean = true, onOpen: () -> Unit): Pair<Modifier, @Composable () -> Unit> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shortcuts by remember(item) { mutableStateOf<List<BareboneShortcut>>(emptyList()) }
    var open by remember(item) { mutableStateOf(false) }
    val web = (item as? Launchable.Web)?.app
    val modifier = Modifier.combinedClickable(
        enabled = enabled && item != null,
        onClick = onOpen,
        onLongClick = if (web == null) null else {
            {
                scope.launch {
                    shortcuts = withContext(Dispatchers.IO) { AppShortcuts.load(context, web) }
                    // An agent-made app always has the menu (Share app), even without shortcuts of its own.
                    open = shortcuts.isNotEmpty() || web.workspaceSlug != null
                }
            }
        },
    )
    val menu: @Composable () -> Unit = {
        if (web != null) {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                shortcuts.forEach { sc ->
                    DropdownMenuItem(
                        text = { Text(sc.name) },
                        onClick = {
                            open = false
                            context.startActivity(
                                WebViewHostActivity.intent(context, web.id, AppShortcuts.absoluteUrl(web.origin, sc.url)),
                            )
                        },
                    )
                }
                // Only agent-made apps have a project folder to share; websites are not files.
                web.workspaceSlug?.let { slug ->
                    DropdownMenuItem(
                        text = { Text("Share app") },
                        onClick = {
                            open = false
                            scope.launch {
                                BundleShare.share(context, slug)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            }
                        },
                    )
                }
            }
        }
    }
    return modifier to menu
}
