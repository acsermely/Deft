package app.barebone.agent

import app.barebone.catalog.Capability

/**
 * apps.preview records everything the app gets from the real bridge, apps.eval returns live values from the page,
 * and apps.debug returns console lines from the app's real runs; the agent reads all three, so they go to the AI
 * provider. For an app that can reach personal data (messages, contacts, location...), the first such call on that
 * app in a session waits for the user to allow it. The answer covers that app and the capabilities the question
 * named, for that session only: a capability the app declares later, a new session, or one reopened after a restart
 * asks again. No Android, so it is unit-tested.
 */
object DeviceDataConsent {
    /** The tools that send real device data to the model. */
    val TOOLS = setOf("apps.preview", "apps.eval", "apps.debug")

    /**
     * Capabilities whose calls or events can carry personal data: what the app reads (messages, contacts, files,
     * accounts, what is on screen or said) and what it sends or writes for the user (message text, numbers).
     * Radios, sensors and system controls are left out: their data is about the device, not the person.
     */
    val SENSITIVE: Set<Capability> = setOf(
        Capability.CONTACTS_READ, Capability.CONTACTS_WRITE,
        Capability.SMS_READ, Capability.SMS_WRITE, Capability.SMS_SEND,
        Capability.CALLLOG_READ, Capability.CALLLOG_WRITE, Capability.CALLS_PLACE, Capability.CALLS_SCREEN,
        Capability.CALENDAR_READ, Capability.CALENDAR_WRITE,
        Capability.FILES_READ, Capability.FILES_WRITE, Capability.MEDIA_READ,
        Capability.NOTIFICATIONS_LISTEN, Capability.ACCESSIBILITY,
        Capability.CLIPBOARD_READ, Capability.CLIPBOARD_WATCH,
        Capability.ACCOUNTS_READ, Capability.APPS_LIST, Capability.USAGE_READ, Capability.DEVICE_ID,
        Capability.LOCATION, Capability.LOCATION_BACKGROUND,
        Capability.CAMERA, Capability.MICROPHONE, Capability.SPEECH_RECOGNIZE,
    )

    const val TITLE = "Share this app's data with the AI?"
    const val ALLOW = "Allow"
    const val DENY = "Don't allow"

    /** What the agent reads when the user says no. */
    const val DECLINED = "declined by the user: they did not allow sending this app's device data to the AI provider " +
        "in this session. Test with apps.verify and apps.test (fake bridge) instead, and do not call apps.preview, " +
        "apps.eval or apps.debug on this app again in this session unless the user asks for it."

    /** The personal-data capabilities among [declared], in declaration order. */
    fun sensitive(declared: Collection<Capability>): List<Capability> = declared.filter { it in SENSITIVE }.distinct()

    /** Whether [tool] must wait for the user's answer first: [sensitive] has a capability [allowed] does not cover. */
    fun needsAsk(tool: String, allowed: Set<Capability>, sensitive: Collection<Capability>): Boolean =
        tool in TOOLS && !allowed.containsAll(sensitive)

    /** The question's text, naming the app, its personal-data capabilities and the model. */
    fun question(appName: String, sensitive: List<Capability>, model: String): String {
        val what = sensitive.joinToString(", ") { it.title }
        val name = appName.ifBlank { "this app" }
        return "To test $name on your phone, the agent records what the app reads and sends and what it logs, and reads it back. " +
            "$name can use: $what. The recording can hold your messages, contacts and other personal data, " +
            "including other people's, and the agent sends what it reads to your AI provider ($model). " +
            "It is also kept with this session on the phone until you delete the session. " +
            "Your answer counts for this session only."
    }
}
