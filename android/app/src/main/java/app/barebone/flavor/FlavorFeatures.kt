package app.barebone.flavor

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.barebone.R
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeService
import app.barebone.bridge.modules.ImeModule
import app.barebone.catalog.Capability
import app.barebone.ime.BareboneInputMethodService
import app.barebone.ime.ImeClipboard
import app.barebone.ime.ImeSpec
import app.barebone.special.SystemAccess
import app.barebone.ui.home.HomeActivity
import app.barebone.workspace.SharedFoldersImpl
import java.util.concurrent.ConcurrentHashMap

/**
 * What is left of the seam between the launcher and its heavier features: the foreground hosting notification,
 * the keyboard (its service hosts a web page with the launcher's WebView setup, so it stays in the app), the
 * accessibility hooks the launcher UI calls, and Documents folders. The rest moved into bridge modules.
 */
object FlavorFeatures {
    private const val TAG = "FlavorFeatures"
    private const val FGS_CHANNEL = "hosting"
    private const val FGS_ID = 1

    // ---- process and boot ----

    // ---- bridge ----

    /**
     * BridgeService is a foreground service here, so incoming SMS and calls reach it from the background.
     * DEVICE-UNCHECKED (flavors): on Android 14+, with Barebone swiped away, send the full build a text and ring it;
     * the "hosting" notification should appear and the SMS app's `android.sms.received` / `android.calls.incoming` arrive,
     * with no ForegroundServiceStartNotAllowedException in logcat.
     */
    fun onServiceStarted(service: BridgeService) {
        val channel = NotificationChannelCompat.Builder(FGS_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(service.getString(R.string.fgs_channel))
            .build()
        NotificationManagerCompat.from(service).createNotificationChannel(channel)
        val pending = PendingIntent.getActivity(
            service,
            0,
            Intent(service, HomeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(service, FGS_CHANNEL)
            .setSmallIcon(app.barebone.bridge.core.R.drawable.ic_notification)
            .setContentTitle(service.getString(R.string.fgs_title))
            .setContentText(service.getString(R.string.fgs_text))
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(service, FGS_ID, notification, types)
    }

    fun registerModules(service: BridgeService, modules: MutableMap<String, BridgeModule>) {
        modules["android.ime"] = ImeModule()
    }

    /**
     * `android.ime.*` only from the keyboard page the launcher's keyboard shows, never from the app's own pages, its
     * background runs or its wallpaper page.
     */
    fun methodRefusal(method: String, background: Boolean, runCapability: Capability): String? =
        if (ImeSpec.methodAllowed(method, background && runCapability == Capability.IME)) null
        else "Only the app's keyboard page can do this"

    /** When a typing call of each app was last written to the audit log. */
    private val imeTypingLogged = ConcurrentHashMap<String, Long>()

    /**
     * Typing is one call per key; successful key calls are logged at most once a minute per app, so the audit
     * log does not become a record of when each key was pressed.
     */
    fun skipAudit(webAppId: String, method: String, outcome: String): Boolean {
        if (outcome != "ok" || method !in ImeSpec.TYPING_METHODS) return false
        val now = System.currentTimeMillis()
        if (!ImeSpec.shouldLogTyping(imeTypingLogged[webAppId], now)) return true
        imeTypingLogged[webAppId] = now
        return false
    }

    /** The service calls startForeground in onCreate / onStartCommand, so it may be started as a foreground one. */
    fun startService(context: Context, intent: Intent) {
        context.startForegroundService(intent)
    }

    val argSchemas: Map<String, ArgSchema> = mapOf(
        // Only from the keyboard page; numbers and key names checked in ImeSpec.
        "android.ime.commitText" to ArgSchema(stringMax = mapOf("text" to ImeSpec.TEXT_MAX)),
        "android.ime.deleteBefore" to ArgSchema(stringMax = mapOf("n" to 8)),
        "android.ime.sendKey" to ArgSchema(stringMax = mapOf("key" to 16)),
        "android.ime.setComposing" to ArgSchema(stringMax = mapOf("text" to ImeSpec.TEXT_MAX)),
        "android.ime.finishComposing" to ArgSchema(),
        "android.ime.hide" to ArgSchema(),
        "android.ime.switchKeyboard" to ArgSchema(),
        "android.ime.setHeight" to ArgSchema(stringMax = mapOf("dp" to 8)),
    )

    // ---- module extensions ----

    suspend fun clipboardWatchStartIme(context: Context, webAppId: String): BridgeOutcome =
        ImeClipboard.watchStart(context, webAppId)

    fun clipboardStopIme(webAppId: String) = ImeClipboard.stop(webAppId)

    // ---- special access ----

    fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? = when (access) {
        SystemAccess.IME -> BareboneInputMethodService.isCurrent(context)
        else -> null
    }

    fun keyboardEnabled(context: Context): Boolean = BareboneInputMethodService.isEnabled(context)

    /**
     * True while a web app holds `android.a11y` and the launcher's service runs: it could press "Keep" in the
     * shade (SystemUI windows stay usable for it), so the reminder then has no buttons and keeping happens on the
     * dashboard, which accessibility cannot touch.
     */
    suspend fun a11yWatching(): Boolean {
        val group = Capability.ACCESSIBILITY.exclusiveGroup ?: return false
        return app.barebone.a11y.A11yHooks.serviceRunning() && app.barebone.BareboneApp.instance.repository.specialHolder(group) != null
    }

    /** While the agent panel shows, the home screen is a guarded screen for accessibility. */
    fun agentPanelShown(shown: Boolean) = app.barebone.a11y.A11yHooks.agentPanelShown(shown)

    // ---- storage ----

    val sharedFolders: SharedFolders? = SharedFoldersImpl
}
