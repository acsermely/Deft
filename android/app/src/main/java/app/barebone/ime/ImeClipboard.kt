package app.barebone.ime

import android.content.ClipboardManager
import android.content.Context
import app.barebone.BareboneApp
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.modules.ClipboardWatchRules
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Full build, `clipboard.watchStart` in IME mode: Android 10+ also lets the phone's chosen keyboard read
 * the clipboard. When the app holds `android.ime` and the launcher's keyboard is the chosen one, its keyboard
 * page may call `watchStart` too: each new copy then goes to that page only, while it listens, never
 * queued, and only while `clipboard.watch` is still granted. It ends with `watchStop` from the page,
 * when the keyboard page is closed, or when the launcher's keyboard is no longer chosen.
 */
object ImeClipboard {
    private class Watcher(
        val manager: ClipboardManager,
        val listener: ClipboardManager.OnPrimaryClipChangedListener,
    )

    private val imeWatchers = ConcurrentHashMap<String, Watcher>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** From the keyboard page, while the launcher's keyboard is the chosen one. */
    suspend fun watchStart(context: Context, webAppId: String): BridgeOutcome = withContext(Dispatchers.Main) {
        if (BareboneInputMethodService.forPage(webAppId) == null) {
            return@withContext BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "The keyboard is not showing this app")
        }
        if (!BareboneInputMethodService.isCurrent(context)) {
            return@withContext BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Barebone's keyboard is not the chosen keyboard")
        }
        val cm = context.getSystemService(ClipboardManager::class.java)
            ?: return@withContext BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Clipboard is not available")
        synchronized(imeWatchers) {
            if (!imeWatchers.containsKey(webAppId)) {
                val listener = ClipboardManager.OnPrimaryClipChangedListener { onChanged(webAppId, cm) }
                cm.addPrimaryClipChangedListener(listener)
                imeWatchers[webAppId] = Watcher(cm, listener)
            }
        }
        BridgeOutcome.Ok()
    }

    /** Main thread. Only to the keyboard page (never queued), while the keyboard is chosen and the grant holds. */
    private fun onChanged(webAppId: String, cm: ClipboardManager) {
        val context = BareboneApp.instance
        if (BareboneInputMethodService.forPage(webAppId) == null || !BareboneInputMethodService.isCurrent(context)) {
            stop(webAppId)
            return
        }
        val text = ClipboardWatchRules.textOf(cm.primaryClip)
        val payload = buildJsonObject { put("text", text?.let { JsonPrimitive(it) } ?: JsonNull) }.toString()
        scope.launch {
            val granted = BareboneApp.instance.repository.grantLevel(webAppId, Capability.CLIPBOARD_WATCH).isGranted()
            withContext(Dispatchers.Main) {
                if (granted) BareboneInputMethodService.forPage(webAppId)?.deliver(webAppId, "clipboard.changed", payload)
                else stop(webAppId)
            }
        }
    }

    /** The keyboard page's watch ends (watchStop, page closed). Main thread. */
    fun stop(webAppId: String) {
        val watcher = synchronized(imeWatchers) { imeWatchers.remove(webAppId) } ?: return
        watcher.manager.removePrimaryClipChangedListener(watcher.listener)
    }
}
