package app.deft.flavor

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.deft.R
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeModule
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeService
import app.deft.bridge.modules.ImeModule
import app.deft.catalog.Capability
import app.deft.ime.DeftInputMethodService
import app.deft.ime.ImeClipboard
import app.deft.ime.ImeSpec
import app.deft.special.SystemAccess
import app.deft.ui.home.HomeActivity
import app.deft.workspace.SharedFoldersImpl
import java.util.concurrent.ConcurrentHashMap

/**
 * The seam between shared code and the heavier modules (SMS, calls, call log, carrier codes, accessibility,
 * keyboard, notification listener, usage stats, device admin, tap to pay, media reads, geofences, Documents
 * folders). A later phase may fold these into the bridge modules themselves.
 */
object FlavorFeatures {
    private const val TAG = "FlavorFeatures"
    private const val FGS_CHANNEL = "hosting"
    private const val FGS_ID = 1

    // ---- process and boot ----

    // ---- bridge ----

    /**
     * BridgeService is a foreground service here, so incoming SMS and calls reach it from the background.
     * DEVICE-UNCHECKED (flavors): on Android 14+, with Deft swiped away, send the full build a text and ring it;
     * the "hosting" notification should appear and the SMS app's `sms.received` / `telephony.incoming` arrive,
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
            .setSmallIcon(app.deft.bridge.core.R.drawable.ic_notification)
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
        modules["ime"] = ImeModule()
    }

    /**
     * `ime.*` only from the keyboard page the launcher's keyboard shows, never from the app's own pages, its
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

    private const val SHORT = 256
    private const val BODY = 4_096

    val argSchemas: Map<String, ArgSchema> = mapOf(
        // Only from the keyboard page; numbers and key names checked in ImeSpec.
        "ime.commitText" to ArgSchema(stringMax = mapOf("text" to ImeSpec.TEXT_MAX)),
        "ime.deleteBefore" to ArgSchema(stringMax = mapOf("n" to 8)),
        "ime.sendKey" to ArgSchema(stringMax = mapOf("key" to 16)),
        "ime.setComposing" to ArgSchema(stringMax = mapOf("text" to ImeSpec.TEXT_MAX)),
        "ime.finishComposing" to ArgSchema(),
        "ime.hide" to ArgSchema(),
        "ime.switchKeyboard" to ArgSchema(),
        "ime.setHeight" to ArgSchema(stringMax = mapOf("dp" to 8)),
    )

    val methodCaps: List<Pair<Capability, List<String>>> = listOf(
        Capability.USAGE_READ to listOf("usage.stats"),
        Capability.MEDIA_READ to listOf("media.query", "media.thumbnail", "media.read"),
        Capability.IME to listOf(
            "ime.commitText", "ime.deleteBefore", "ime.sendKey", "ime.setComposing", "ime.finishComposing",
            "ime.hide", "ime.switchKeyboard", "ime.setHeight",
        ),
    )

    val eventCaps: List<Pair<Capability, List<String>>> = listOf(
        Capability.IME to listOf("ime.start", "ime.finish"),
    )

    // ---- module extensions ----

    suspend fun clipboardWatchStartIme(context: Context, webAppId: String): BridgeOutcome =
        ImeClipboard.watchStart(context, webAppId)

    fun clipboardStopIme(webAppId: String) = ImeClipboard.stop(webAppId)


    // ---- grants, roles, uninstall ----

    // ---- special access ----

    fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? = when (access) {
        SystemAccess.IME -> DeftInputMethodService.isCurrent(context)
        else -> null
    }

    fun keyboardEnabled(context: Context): Boolean = DeftInputMethodService.isEnabled(context)

    /**
     * True while a web app holds `accessibility` and the launcher's service runs: it could press "Keep" in the
     * shade (SystemUI windows stay usable for it), so the reminder then has no buttons and keeping happens on the
     * dashboard, which accessibility cannot touch.
     */
    suspend fun a11yWatching(): Boolean {
        val group = Capability.ACCESSIBILITY.exclusiveGroup ?: return false
        return app.deft.a11y.A11yHooks.serviceRunning() && app.deft.DeftApp.instance.repository.specialHolder(group) != null
    }

    /** While the agent panel shows, the home screen is a guarded screen for accessibility. */
    fun agentPanelShown(shown: Boolean) = app.deft.a11y.A11yHooks.agentPanelShown(shown)

    // ---- storage ----

    val sharedFolders: SharedFolders? = SharedFoldersImpl
}
