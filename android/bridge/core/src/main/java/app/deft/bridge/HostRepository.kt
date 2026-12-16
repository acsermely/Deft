package app.deft.bridge

import app.deft.catalog.Capability
import app.deft.catalog.GrantLevel
import app.deft.data.AlarmEntity
import app.deft.data.InstalledWebApp

/**
 * What bridge modules need from the launcher's database: apps, grants, the audit log and the event queue. The launcher
 * implements it (AppRepository); modules never see Room. Add a method here only when a module needs it.
 */
interface HostRepository {
    suspend fun allApps(): List<InstalledWebApp>
    suspend fun getApp(id: String): InstalledWebApp?
    suspend fun bySlug(slug: String): InstalledWebApp?

    suspend fun grantLevel(webAppId: String, capability: Capability): GrantLevel
    suspend fun grantedCapabilities(webAppId: String): List<Capability>
    suspend fun declaredCapabilities(webAppId: String): List<Capability>
    suspend fun deniedByUser(webAppId: String, capability: Capability): Boolean
    suspend fun setGrant(webAppId: String, capability: Capability, level: GrantLevel, byUser: Boolean = true)
    suspend fun keepGrant(webAppId: String, capability: Capability)

    /** The background triggers the app's manifest declares (`push`, `boot`, `periodic:60`, ...). */
    fun backgroundTriggers(app: InstalledWebApp): List<String>

    /** The one app holding exclusive special group [group], or null. */
    suspend fun specialHolder(group: String): String?
    suspend fun smsHolderId(): String?
    suspend fun telephonyHolderId(): String?
    suspend fun paymentHolderId(): String?
    suspend fun hceHolderId(): String?

    /** One audit row. [metadata] is short JSON, never user content. */
    suspend fun log(
        webAppId: String?,
        source: String,
        capability: String,
        method: String?,
        outcome: String,
        metadata: String? = null,
    )

    /** Last successful use of [capability] by the app, or null. */
    suspend fun lastUsed(webAppId: String, capability: String): Long?

    /** Queues an event for the app's next open. */
    suspend fun enqueueEvent(webAppId: String, event: String, payloadJson: String)

    // Alarms (the table is shared storage; the alarms module owns the logic).
    suspend fun insertAlarm(row: AlarmEntity)
    suspend fun getAlarm(id: String): AlarmEntity?
    suspend fun deleteAlarm(id: String)
    suspend fun alarmsForApp(webAppId: String): List<AlarmEntity>
    suspend fun pendingAlarms(): List<AlarmEntity>

    // Network policy.
    suspend fun networkBlocked(webAppId: String): Boolean
    suspend fun internetSocketsAllowed(webAppId: String): Boolean
    suspend fun networkFor(app: InstalledWebApp): List<String>

    fun passkeyRpIdsFor(app: InstalledWebApp): List<String>

    /** The folder the user picked for the app (`files.pickTree`); null forgets it. */
    suspend fun setFilesTreeUri(id: String, uri: String?)

    /** One row of the app's network log: [url] reached (or refused) by [kind] (`net.fetch`). */
    fun logNetwork(webAppId: String, url: String, kind: String, allowed: Boolean)

    /** One row of the app's network log for a socket target (`tcp`, `udp`). */
    fun logSocket(webAppId: String, host: String, port: Int, kind: String, allowed: Boolean)

    /** The launcher serves [app] from local files (an agent-made or bundled app), not from its https origin. */
    fun servesLocally(app: InstalledWebApp): Boolean

    /**
     * The app's own file at [url] when the launcher serves the app from local files (an agent-made or bundled app), or
     * null for a remote app. Used to read same-origin images (media artwork).
     */
    fun localResource(app: InstalledWebApp, url: String): android.webkit.WebResourceResponse?
}
