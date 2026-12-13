package app.deft.flavor

import android.app.Application
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.deft.R
import app.deft.a11y.A11yGuard
import app.deft.a11y.DeftAccessibilityService
import app.deft.admin.DeftDeviceAdminReceiver
import app.deft.bridge.A11ySpec
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeModule
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
import app.deft.bridge.BridgeService
import app.deft.bridge.BulkRows
import app.deft.bridge.FullBridgeEvents
import app.deft.bridge.GeofenceSpec
import app.deft.bridge.NotificationsSpec
import app.deft.bridge.modules.A11yModule
import app.deft.bridge.modules.AdminModule
import app.deft.bridge.modules.CallsModule
import app.deft.bridge.modules.ImeModule
import app.deft.bridge.modules.MediaModule
import app.deft.bridge.modules.NfcModule
import app.deft.bridge.modules.NotificationsModule
import app.deft.bridge.modules.SmsModule
import app.deft.bridge.modules.TelephonyModule
import app.deft.bridge.modules.UsageModule
import app.deft.catalog.Capability
import app.deft.data.AppRepository
import app.deft.ime.DeftInputMethodService
import app.deft.ime.ImeClipboard
import app.deft.ime.ImeSpec
import app.deft.location.GeofenceUse
import app.deft.nfc.DeftPaymentApduService
import app.deft.nfc.NfcPayment
import app.deft.notifications.DeftNotificationListener
import app.deft.special.SystemAccess
import app.deft.telephony.ScreeningSpec
import app.deft.ui.home.HomeActivity
import app.deft.workspace.SharedFoldersImpl
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The full build's side of the seam between shared code and the code only this build has (SMS, calls, call log,
 * carrier codes, accessibility, keyboard, notification listener, usage stats, device admin, tap to pay, media
 * reads, geofences, Documents folders). Same API as src/play/java/app/deft/flavor/FlavorFeatures.kt.
 */
object FlavorFeatures {
    const val FULL = true

    private const val TAG = "FlavorFeatures"
    private const val FGS_CHANNEL = "hosting"
    private const val FGS_ID = 1

    // ---- process and boot ----

    fun onAppCreate(app: Application) {
        // Lets the accessibility service know when a grant or confirm screen shows.
        A11yGuard.install(app)
    }

    /** Geofences are proximity alerts, which an update or a force stop drops. */
    fun onAppStarted(context: Context, repository: AppRepository) {
        Thread {
            runCatching { kotlinx.coroutines.runBlocking { GeofenceUse.restore(context, repository) } }
                .onFailure { Log.w(TAG, "geofence restore failed", it) }
        }.start()
    }

    /** Android forgets proximity alerts on reboot; register the geofences again. */
    suspend fun onBoot(context: Context, repository: AppRepository) {
        GeofenceUse.restore(context, repository)
    }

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
            .setSmallIcon(R.drawable.ic_notification)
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
        modules["telephony"] = TelephonyModule(service)
        modules["sms"] = SmsModule(service)
        // media.query/thumbnail/read; the session methods go on to MediaSessionModule.
        modules["media"] = MediaModule(service)
        modules["usage"] = UsageModule(service)
        modules["notifications"] = NotificationsModule(service)
        modules["a11y"] = A11yModule(service)
        modules["admin"] = AdminModule(service)
        modules["ime"] = ImeModule()
        modules["calls"] = CallsModule()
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

    suspend fun handleServiceIntent(service: BridgeService, intent: Intent): Boolean = FullBridgeEvents.handle(service, intent)

    /** The service calls startForeground in onCreate / onStartCommand, so it may be started as a foreground one. */
    fun startService(context: Context, intent: Intent) {
        context.startForegroundService(intent)
    }

    private const val SHORT = 256
    private const val BODY = 4_096

    val argSchemas: Map<String, ArgSchema> = mapOf(
        "sms.listThreads" to ArgSchema(stringMax = mapOf("limit" to 8, "offset" to 12)),
        "sms.listMessages" to ArgSchema(stringMax = mapOf("threadId" to SHORT, "limit" to 8, "offset" to 12)),
        "sms.send" to ArgSchema(
            stringMax = mapOf("to" to 32, "body" to BODY, "subscriptionId" to 12),
        ),
        "sms.sendMms" to ArgSchema(
            stringMax = mapOf("to" to 32, "body" to BODY, "base64" to 400_000, "mime" to 80),
        ),
        "sms.markRead" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "sms.delete" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "telephony.call" to ArgSchema(stringMax = mapOf("e164" to 32, "subscriptionId" to 12)),
        "telephony.listSims" to ArgSchema(),
        "telephony.blockedList" to ArgSchema(),
        "telephony.block" to ArgSchema(stringMax = mapOf("e164" to 32)),
        "telephony.unblock" to ArgSchema(stringMax = mapOf("e164" to 32)),
        "telephony.ussd" to ArgSchema(stringMax = mapOf("code" to 32, "subscriptionId" to 12)),
        "telephony.answer" to ArgSchema(),
        "telephony.reject" to ArgSchema(),
        "telephony.end" to ArgSchema(),
        "telephony.hold" to ArgSchema(),
        "telephony.dtmf" to ArgSchema(stringMax = mapOf("digit" to 1)),
        "telephony.listCalls" to ArgSchema(stringMax = mapOf("limit" to 8, "offset" to 12)),
        "telephony.deleteCall" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "media.query" to ArgSchema(
            stringMax = mapOf("kind" to 8, "since" to 20, "limit" to 8, "offset" to 12),
        ),
        "media.thumbnail" to ArgSchema(stringMax = mapOf("id" to 20, "kind" to 8, "size" to 4)),
        "media.read" to ArgSchema(stringMax = mapOf("id" to 20, "kind" to 8)),
        "nfc.paymentRegister" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "nfc.paymentUnregister" to ArgSchema(),
        "nfc.paymentRespond" to ArgSchema(stringMax = mapOf("requestId" to SHORT, "base64" to 6_000)),
        // Package names are at most 255 characters; usage times are epoch milliseconds.
        "usage.stats" to ArgSchema(stringMax = mapOf("sinceMs" to 20, "untilMs" to 20)),
        "location.geofenceAdd" to ArgSchema(
            stringMax = mapOf(
                "id" to GeofenceSpec.ID_MAX, "lat" to 32, "lng" to 32, "radiusM" to 24, "expiresMs" to 24,
            ),
        ),
        "location.geofenceRemove" to ArgSchema(stringMax = mapOf("id" to GeofenceSpec.ID_MAX)),
        "location.geofenceList" to ArgSchema(),
        // No arguments.
        "admin.lockNow" to ArgSchema(),
        "admin.status" to ArgSchema(),
        // Action and flags checked in ScreeningSpec.parseRespond.
        "calls.screenRespond" to ArgSchema(
            stringMax = mapOf(
                "callId" to ScreeningSpec.CALL_ID_MAX,
                "action" to 16, "skipLog" to 8, "skipNotification" to 8,
            ),
        ),
        // Only from the keyboard page; numbers and key names checked in ImeSpec.
        "ime.commitText" to ArgSchema(stringMax = mapOf("text" to ImeSpec.TEXT_MAX)),
        "ime.deleteBefore" to ArgSchema(stringMax = mapOf("n" to 8)),
        "ime.sendKey" to ArgSchema(stringMax = mapOf("key" to 16)),
        "ime.setComposing" to ArgSchema(stringMax = mapOf("text" to ImeSpec.TEXT_MAX)),
        "ime.finishComposing" to ArgSchema(),
        "ime.hide" to ArgSchema(),
        "ime.switchKeyboard" to ArgSchema(),
        "ime.setHeight" to ArgSchema(stringMax = mapOf("dp" to 8)),
        // Android notification keys are "<user>|<package>|<id>|<tag>|<uid>"; replies at most 1000 characters.
        "notifications.active" to ArgSchema(),
        "notifications.dismiss" to ArgSchema(stringMax = mapOf("key" to NotificationsSpec.KEY_MAX)),
        "notifications.reply" to ArgSchema(
            stringMax = mapOf("key" to NotificationsSpec.KEY_MAX, "actionIndex" to 4, "text" to NotificationsSpec.REPLY_MAX),
        ),
        "notifications.open" to ArgSchema(stringMax = mapOf("key" to NotificationsSpec.KEY_MAX)),
        // Numbers are short; setText at most A11ySpec.SET_TEXT_MAX; a path has at most 50 points.
        "a11y.windowTree" to ArgSchema(stringMax = mapOf("maxDepth" to 8, "maxNodes" to 8)),
        "a11y.perform" to ArgSchema(
            stringMax = mapOf("nodeId" to A11ySpec.NODE_ID_MAX, "action" to 32, "text" to A11ySpec.SET_TEXT_MAX),
        ),
        "a11y.gesture" to ArgSchema(
            stringMax = mapOf("durationMs" to 8),
            arrayMax = mapOf("path" to A11ySpec.MAX_POINTS),
        ),
        "a11y.global" to ArgSchema(stringMax = mapOf("action" to 32)),
    )

    /** Irreversible: confirmed every time, even right after a tap. */
    val alwaysConfirm: Set<String> = setOf("telephony.ussd")

    fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (method) {
            "sms.send" -> "Send SMS to ${s("to")}:\n${s("body")}"
            "sms.sendMms" -> "Send MMS to ${s("to")}\n${s("body")}"
            "telephony.call" -> "Place a call to ${s("e164")}"
            "telephony.ussd" -> "Send code ${s("code")} to your carrier"
            else -> null
        }
    }

    val methodCaps: List<Pair<Capability, List<String>>> = listOf(
        Capability.SMS_READ to listOf("sms.listThreads", "sms.listMessages"),
        Capability.SMS_WRITE to listOf("sms.markRead", "sms.delete"),
        Capability.SMS_SEND to listOf("sms.send", "sms.sendMms"),
        Capability.CALLS_PLACE to listOf("telephony.call", "telephony.listSims"),
        Capability.CALLS_BLOCK to listOf("telephony.blockedList", "telephony.block", "telephony.unblock"),
        Capability.USSD to listOf("telephony.ussd"),
        Capability.CALLS_CONTROL to listOf("telephony.answer", "telephony.reject", "telephony.end", "telephony.hold", "telephony.dtmf"),
        Capability.CALLLOG_READ to listOf("telephony.listCalls"),
        Capability.CALLLOG_WRITE to listOf("telephony.deleteCall"),
        Capability.USAGE_READ to listOf("usage.stats"),
        Capability.MEDIA_READ to listOf("media.query", "media.thumbnail", "media.read"),
        // watchBackground / watchStop stay under `location` (a location fgs session), as in the play build.
        Capability.LOCATION_BACKGROUND to listOf("location.geofenceAdd", "location.geofenceRemove", "location.geofenceList"),
        Capability.NOTIFICATIONS_LISTEN to listOf("notifications.active", "notifications.dismiss", "notifications.reply", "notifications.open"),
        Capability.ACCESSIBILITY to listOf("a11y.windowTree", "a11y.perform", "a11y.gesture", "a11y.global"),
        Capability.DEVICE_ADMIN to listOf("admin.lockNow", "admin.status"),
        Capability.IME to listOf(
            "ime.commitText", "ime.deleteBefore", "ime.sendKey", "ime.setComposing", "ime.finishComposing",
            "ime.hide", "ime.switchKeyboard", "ime.setHeight",
        ),
        Capability.CALLS_SCREEN to listOf("calls.screenRespond"),
        Capability.NFC_HCE_PAYMENT to listOf("nfc.paymentRegister", "nfc.paymentUnregister", "nfc.paymentRespond"),
    )

    val eventCaps: List<Pair<Capability, List<String>>> = listOf(
        Capability.SMS_READ to listOf("sms.received", "sms.mmsReceived", "sms.composeRequested"),
        Capability.CALLS_CONTROL to listOf("telephony.incoming", "telephony.state", "telephony.ended"),
        Capability.NOTIFICATIONS_LISTEN to listOf("notifications.posted", "notifications.removed"),
        Capability.ACCESSIBILITY to listOf("a11y.event"),
        Capability.LOCATION_BACKGROUND to listOf("location.geofence"),
        Capability.NFC_HCE_PAYMENT to listOf("nfc.paymentCommand", "nfc.paymentDeactivated"),
        Capability.IME to listOf("ime.start", "ime.finish"),
        Capability.CALLS_SCREEN to listOf("calls.screening"),
    )

    // ---- background runs ----

    /**
     * Sends another app's tap action, which usually opens a screen. No a11y.* method is listed: they act on
     * whatever app is in front, never the holder's hidden run page. admin.lockNow is not listed either: locking
     * on a trigger is its point; it is limited to one lock every 30 seconds instead.
     */
    val uiMethods: Set<String> = setOf("notifications.open")

    /** List calls that ask the user first above [BulkRows.CONFIRM_ABOVE] rows, with their default limit. */
    private val BULK_DEFAULTS: Map<String, Int> = mapOf(
        "sms.listThreads" to 100,
        "sms.listMessages" to BulkRows.DEFAULT_LIMIT,
        "telephony.listCalls" to BulkRows.DEFAULT_LIMIT,
    )

    fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean {
        val default = BULK_DEFAULTS[method] ?: return false
        val raw = (args["limit"] as? JsonPrimitive)?.intOrNull
        return BulkRows.needsConfirm(BulkRows.limit(raw, default))
    }

    fun urgentMs(trigger: String): Long? =
        if (trigger == app.deft.background.BackgroundTriggers.SCREENING) ScreeningSpec.DEADLINE_MS else null

    // ---- module extensions ----

    suspend fun clipboardWatchStartIme(context: Context, webAppId: String): BridgeOutcome =
        ImeClipboard.watchStart(context, webAppId)

    fun clipboardStopIme(webAppId: String) = ImeClipboard.stop(webAppId)

    suspend fun locationMethod(context: Context, request: BridgeRequest): BridgeOutcome? = GeofenceUse.method(context, request)

    fun nfcMethod(module: NfcModule, context: Context, request: BridgeRequest): BridgeOutcome? =
        NfcPayment.method(module, context, request)

    // ---- grants, roles, uninstall ----

    suspend fun afterGrantsChanged(context: Context, repository: AppRepository, webAppId: String) {
        // Geofences end when `location` or `location.background` is gone.
        runCatching { GeofenceUse.recheckGrants(context, repository, webAppId) }
        // With no payment holder its AIDs go now, not only in the later RoleComponents sync.
        if (repository.paymentHolderId() == null) runCatching { DeftPaymentApduService.clearAids(context) }
    }

    fun onUninstall(context: Context, webAppId: String) {
        runCatching { GeofenceUse.forgetApp(context, webAppId) }
    }

    /**
     * With no payment holder, the last holder's AIDs go, so a later holder never gets commands for AIDs it did
     * not register (Android keeps dynamic AIDs across restarts). `device.admin` has no component to switch: the
     * receiver must stay enabled for Android's activation screen, so with no holder the device admin goes off.
     */
    suspend fun onRoleSync(context: Context, repository: AppRepository, held: Set<String>) {
        if (Capability.NFC_HCE_PAYMENT.exclusiveGroup !in held) {
            runCatching { DeftPaymentApduService.clearAids(context) }
        }
        val adminGroup = Capability.DEVICE_ADMIN.exclusiveGroup ?: return
        if (repository.specialHolder(adminGroup) == null && DeftDeviceAdminReceiver.isActive(context)) {
            runCatching {
                context.getSystemService(DevicePolicyManager::class.java)
                    ?.removeActiveAdmin(DeftDeviceAdminReceiver.component(context))
            }.onFailure { Log.w(TAG, "device admin not removed", it) }
        }
    }

    // ---- special access ----

    fun systemAccessGranted(context: Context, access: SystemAccess): Boolean = when (access) {
        // The launcher's own service component, not just any service of this package.
        SystemAccess.ACCESSIBILITY -> A11ySpec.enabledIn(
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            context.packageName,
            DeftAccessibilityService::class.java.name,
        )
        // The launcher's own listener component, not just any listener of this package.
        SystemAccess.NOTIFICATION_LISTENER -> context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(DeftNotificationListener.component(context)) == true
        SystemAccess.DEVICE_ADMIN -> DeftDeviceAdminReceiver.isActive(context)
        SystemAccess.IME -> DeftInputMethodService.isCurrent(context)
        SystemAccess.PAYMENT_DEFAULT -> DeftPaymentApduService.isDefault(context)
        else -> false
    }

    fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? = when (access) {
        SystemAccess.DEVICE_ADMIN -> Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, DeftDeviceAdminReceiver.component(context))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Deft only uses this to lock the screen for the one app you chose. It cannot erase the phone or change your screen lock.",
            )
        SystemAccess.PAYMENT_DEFAULT -> DeftPaymentApduService.requestDefaultIntent(context)
        else -> null
    }

    fun notificationListenerComponent(context: Context): String = DeftNotificationListener.component(context).flattenToString()

    fun accessibilityComponent(context: Context): String =
        ComponentName(context, DeftAccessibilityService::class.java).flattenToString()

    fun keyboardEnabled(context: Context): Boolean = DeftInputMethodService.isEnabled(context)

    /** A connected listener or accessibility service starts forwarding and shows "in use" now. */
    fun onSpecialGranted(context: Context, cap: Capability) {
        if (cap == Capability.NOTIFICATIONS_LISTEN) DeftNotificationListener.syncUse(context)
        if (cap == Capability.ACCESSIBILITY) DeftAccessibilityService.syncUse(context)
    }

    /**
     * True while a web app holds `accessibility` and the launcher's service runs: it could press "Keep" in the
     * shade (SystemUI windows stay usable for it), so the reminder then has no buttons and keeping happens on the
     * dashboard, which accessibility cannot touch.
     */
    suspend fun a11yWatching(): Boolean =
        DeftAccessibilityService.instance != null &&
            app.deft.DeftApp.instance.repository.specialHolder(A11ySpec.GROUP) != null

    /** While the agent panel shows, the home screen is a guarded screen for accessibility. */
    fun agentPanelShown(shown: Boolean) = A11yGuard.agentPanelShown(shown)

    // ---- storage ----

    val sharedFolders: SharedFolders? = SharedFoldersImpl

    // ---- agent ----

    /** Appended to the agent's SKILL.md: the shared text is written for both builds. */
    val agentSkillNote: String =
        "\n## This build\n\nThis is Deft Full. Besides what the shared docs describe, it has SMS, calls, call log, " +
            "carrier codes, call screening, accessibility, a keyboard (manifest `keyboard.page` with `ime`), the " +
            "notification listener, usage stats, device admin, tap to pay, media reads and geofences; the js-bridge " +
            "docs mark them \"full build only\". An app that declares one will not install on Deft from Google Play; " +
            "say so when you add one.\n"
}
