package app.barebone.background

import app.barebone.bridge.BridgeArgs
import app.barebone.catalog.Capability
import kotlinx.serialization.json.JsonObject

/**
 * What a background run may not do, and which triggers a manifest declares. Pure,
 * unit tested. Checked centrally in `BridgeService.invoke` for every call from a run.
 */
object BackgroundPolicy {
    /** Trigger name of the dashboard's "Run now"; allowed whatever the manifest declares. */
    const val MANUAL = "manual"

    /**
     * Methods that open a screen, a picker or a system prompt (besides confirm-each and
     * [BridgeArgs.ALWAYS_CONFIRM]). Keystore use can ask for a fingerprint, so it counts too.
     */
    val UI_METHODS: Set<String> = setOf(
        "files.pickTree", "files.pickMedia", "files.saveAs", "files.share", "files.openWith",
        "android.intents.open", "android.intents.share", "android.intents.start", "android.intents.startForResult",
        "nfc.read", "usb.requestPermission", "android.ble.enable", "android.ble.createBond",
        "android.tiles.request", "dnd.requestAccess", "wifi.openPanel", "apps.launch", "auth.start",
        "keystore.sign", "keystore.encrypt", "keystore.decrypt",
        // The system passkey sheet.
        "passkeys.status", "passkeys.create", "passkeys.get",
        // Posts an ongoing notification, and Android 14 starts location and microphone
        // services only while the launcher is in front. foreground.update and foreground.stop stay allowed.
        "foreground.start",
    )

    /** True when [method] would show the user something; a run gets `needs_foreground` instead. */
    fun needsForeground(method: String, args: JsonObject, capability: Capability): Boolean {
        if (capability.confirmEach || method in BridgeArgs.ALWAYS_CONFIRM || method in UI_METHODS) return true
        // android.notifications.open, and SMS / call log lists large enough to ask first.
        return method in app.barebone.bridge.BridgeModules.uiMethods || app.barebone.bridge.BridgeModules.bulkNeedsConfirm(method, args)
    }

    /**
     * An agent tool run happens while the agent screen is in front, so a confirm-each action (and the always-confirm
     * methods) may show its small dialog. Anything else that opens a screen, a picker or a system prompt is still
     * `needs_foreground`: the agent must not drive full screens.
     */
    fun needsForegroundForTool(method: String, args: JsonObject): Boolean {
        return method in UI_METHODS || method in app.barebone.bridge.BridgeModules.uiMethods ||
            app.barebone.bridge.BridgeModules.bulkNeedsConfirm(method, args)
    }

    /** Whether [triggers] (manifest entries) cover the trigger [name]; `periodic` matches `periodic:N`. */
    fun declares(triggers: List<String>, name: String): Boolean = BackgroundTriggers.declares(triggers, name)

    /** The minutes of the `periodic:N` entry, or null (for the scheduler). */
    fun periodicMinutes(triggers: List<String>): Int? = BackgroundTriggers.periodicMinutes(triggers)
}
