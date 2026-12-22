package app.barebone.special

import app.barebone.bridge.BridgeModules
import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.barebone.catalog.Capability

/**
 * Android's own special-access switches that the launcher must hold before a
 * special capability can work. The FL grant is per app; this switch is launcher-wide, so the
 * grant sheet opens the system screen once and reads the state back.
 *
 * Accessibility, notification access, usage access, all-the-time location, device admin, keyboard, call
 * screening and default payment app serve the full build's capabilities only
 * (SMS, calls, accessibility, keyboard and so on).
 */
enum class SystemAccess(
    val label: String,
    val action: String,
    /** The Android role this step requests with [RoleManager.createRequestRoleIntent]; [action] is where to undo it. */
    val role: String? = null,
) {
    ACCESSIBILITY("Accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS),
    NOTIFICATION_LISTENER("Notification access", Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
    USAGE_ACCESS("Usage access", Settings.ACTION_USAGE_ACCESS_SETTINGS),
    /** Every file in shared storage (`files.all`), a plain capability with its own Android switch. */
    ALL_FILES("All files access", Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION),
    DND_ACCESS("Do Not Disturb access", Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),

    /**
     * Android's "Allow all the time" location. A runtime permission, but on Android 11
     * and newer it must be asked on its own, after precise or approximate location, and the
     * request opens the launcher's location settings page. [settingsIntent] with a context is
     * the launcher's app info page, for when Android no longer shows the request.
     */
    BACKGROUND_LOCATION("Location: Allow all the time", Settings.ACTION_APPLICATION_DETAILS_SETTINGS),

    /** Barebone as the phone's default browser (`android.role.browser`). */
    ROLE_BROWSER("Default browser", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, RoleManager.ROLE_BROWSER),

    /**
     * Barebone as the digital assistant (`android.role.assistant`). Many phones do not
     * let apps request this role; the sheet then sends the user to Default apps.
     */
    ROLE_ASSISTANT("Digital assistant app", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, RoleManager.ROLE_ASSISTANT),

    /** Barebone's device admin, lock only (`android.admin`). Undone in Security settings. */
    DEVICE_ADMIN("Device admin app", Settings.ACTION_SECURITY_SETTINGS),

    /**
     * Barebone's live wallpaper as the phone's wallpaper (`android.wallpaper`). Android's
     * preview screen sets it; the user picks another wallpaper under Wallpaper ([Intent.ACTION_SET_WALLPAPER]).
     */
    WALLPAPER("Live wallpaper", Intent.ACTION_SET_WALLPAPER),

    /**
     * Barebone's keyboard as the phone's keyboard (`android.ime`). Two Android steps: turn
     * it on in keyboard settings ([settingsIntent]), then choose it in the system keyboard picker
     * (`InputMethodManager.showInputMethodPicker`). Granted only when it is on and chosen.
     */
    IME("Keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS),

    /**
     * Barebone screens calls (`android.calls.screen`). Already true while it is the
     * default phone app (Android binds the dialer's screening service for every call); otherwise
     * Android's call screening role ("Caller ID and spam app") is requested.
     */
    CALL_SCREENING("Caller ID and spam app", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, RoleManager.ROLE_CALL_SCREENING),

    /**
     * Barebone's payment card emulation service as the phone's default payment
     * app (`android.nfc.payment`). Android's own question ([requestIntent]); undone under Contactless payments.
     */
    PAYMENT_DEFAULT("Default payment app", Settings.ACTION_NFC_PAYMENT_SETTINGS),
    ;

    fun settingsIntent(): Intent = Intent(action)

    /**
     * The most direct screen for this step: the launcher's own page where Android has one (the notification
     * listener's detail page on Android 11 and newer, the app's page with a package URI), otherwise [settingsIntent].
     */
    fun settingsIntent(context: Context): Intent =
        SpecialAccessFlow.intents(context, this).firstOrNull() ?: Intent(action)

    /**
     * Android's role request for [role], or null when this is not a role or the phone
     * does not offer the role (some phones leave roles out).
     */
    fun roleRequestIntent(context: Context): Intent? {
        val name = role ?: return null
        val rm = context.getSystemService(RoleManager::class.java) ?: return null
        if (!rm.isRoleAvailable(name)) return null
        return rm.createRequestRoleIntent(name)
    }

    /**
     * Android's own request screen, started for a result: the role request, or the
     * device admin activation. Null for steps that open a settings screen instead, or when the phone
     * does not offer the role.
     */
    fun requestIntent(context: Context): Intent? = when (this) {
        // the device admin activation and the default payment app question.
        DEVICE_ADMIN, PAYMENT_DEFAULT, WALLPAPER -> BridgeModules.systemAccessRequestIntent(context, this)
        else -> roleRequestIntent(context)
    }

    /** True when this step is Android's own request screen ([requestIntent]), not a settings switch. */
    val asksInPlace: Boolean get() = role != null || this == DEVICE_ADMIN || this == WALLPAPER || this == PAYMENT_DEFAULT

    fun isGranted(context: Context): Boolean {
        val pkg = context.packageName
        // The default dialer screens calls without the call screening role.
        if (this == CALL_SCREENING) {
            val rm = context.getSystemService(RoleManager::class.java) ?: return false
            return rm.isRoleHeld(RoleManager.ROLE_DIALER) || rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }
        role?.let { name ->
            return context.getSystemService(RoleManager::class.java)?.isRoleHeld(name) == true
        }
        return when (this) {
            // the launcher's own accessibility service, notification listener, device admin,
            // keyboard and payment service. The play build has none of these components, so never granted.
            ACCESSIBILITY, NOTIFICATION_LISTENER, DEVICE_ADMIN, IME, PAYMENT_DEFAULT, WALLPAPER ->
                BridgeModules.systemAccessGranted(context, this)
            USAGE_ACCESS -> {
                val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkg) ==
                    AppOpsManager.MODE_ALLOWED
            }
            ALL_FILES -> Environment.isExternalStorageManager()
            DND_ACCESS -> context.getSystemService(NotificationManager::class.java)
                ?.isNotificationPolicyAccessGranted == true
            BACKGROUND_LOCATION -> ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            ROLE_BROWSER, ROLE_ASSISTANT, CALL_SCREENING -> false // handled above
        }
    }

    companion object {
        /**
         * The Android access a bridge call needs for [cap] when it reports OS_PERMISSION_MISSING: the special
         * ones from [forCapability], and the plain capabilities with an access of their own.
         */
        fun forAsk(cap: Capability): SystemAccess? = when (cap) {
            Capability.DND -> DND_ACCESS
            Capability.FILES_ALL -> ALL_FILES
            else -> forCapability(cap)
        }

        fun forCapability(cap: Capability): SystemAccess? = when (cap) {
            Capability.ACCESSIBILITY -> ACCESSIBILITY
            Capability.NOTIFICATIONS_LISTEN -> NOTIFICATION_LISTENER
            Capability.USAGE_READ -> USAGE_ACCESS
            Capability.LOCATION_BACKGROUND -> BACKGROUND_LOCATION
            Capability.ROLE_BROWSER -> ROLE_BROWSER
            Capability.ROLE_ASSISTANT -> ROLE_ASSISTANT
            Capability.DEVICE_ADMIN -> DEVICE_ADMIN
            Capability.WALLPAPER -> WALLPAPER
            Capability.IME -> IME
            Capability.CALLS_SCREEN -> CALL_SCREENING
            Capability.NFC_HCE_PAYMENT -> PAYMENT_DEFAULT
            else -> null
        }
    }
}
