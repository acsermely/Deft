package app.barebone.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "web_apps")
data class WebAppEntity(
    @PrimaryKey val id: String,
    val name: String,
    val startUrl: String,
    val origin: String,
    val manifestUrl: String,
    val requiredCapabilitiesJson: String,
    val filesAllAccess: Boolean = false,
    val filesTreeUri: String? = null,
    val confirmBiometric: Boolean = false,
    val workspaceSlug: String? = null,
    val pinned: Boolean = false,
    val lastOpenedAt: Long? = null,
    val catalogHash: String? = null,
    val tier: String = "local",
    val originId: String? = null,
    /** Installed websites ([app.barebone.registry.WebsiteApps.TIER]): the W3C manifest scope, else null. */
    val scope: String? = null,
    val themeColor: String? = null,
    val backgroundColor: String? = null,
    val display: String? = null,
    /** The manifest's `barebone` member as last fetched, diffed on every launch; null when it has none. */
    val bareboneJson: String? = null,
    val iconUrl: String? = null,
    /** When the manifest was last fetched (ms), so a launch refetches it at most every few minutes. */
    val manifestCheckedAt: Long? = null,
)

/**
 * Agent-tool consent rows ([AppRepository.unconsentedTools]): one row per consented tool
 * (`name@fingerprint`, source [ToolConsent.SOURCE_TOOL]), and one [ToolConsent.SOURCE_OFF] row while the
 * dashboard switch "Let the agent use this app's tools" is off.
 */
@Entity(tableName = "tool_consent", primaryKeys = ["webAppId", "key", "source"])
data class ToolConsentEntity(
    val webAppId: String,
    val key: String,
    val source: String,
)

/** Source names of the [ToolConsentEntity] rows. */
object ToolConsent {
    const val SOURCE_TOOL = "tool"
    const val SOURCE_OFF = "tools-off"
    const val OFF_MARK = "off"
}

@Entity(tableName = "grants", primaryKeys = ["webAppId", "capability"])
data class GrantEntity(
    val webAppId: String,
    val capability: String,
    val level: String,
    /** When this row was last written or kept; drives the special-access review. */
    @ColumnInfo(defaultValue = "0") val grantedAt: Long = System.currentTimeMillis(),
    /**
     * Special rows only: the user turned the grant off (dashboard, or the review's removal). A DENIED
     * row without this flag is "asks later" (the consent screen, install), and a bridge call may open the sheet.
     */
    @ColumnInfo(defaultValue = "0") val deniedByUser: Boolean = false,
)

/**
 * The three indices match the queries in [UsageLogDao]: the per-method reads (background runs, the hourly limit), the
 * special-access "last use" and the newest-first audit. Without them each read scanned the whole table, which grows with
 * every bridge call. Migration 16 -> 17 creates them under Room's names.
 */
@Entity(
    tableName = "usage_log",
    indices = [
        Index(value = ["webAppId", "method", "timestamp"]),
        Index(value = ["webAppId", "capability", "outcome", "timestamp"]),
        Index(value = ["timestamp"]),
    ],
)
data class UsageLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val webAppId: String?,
    val source: String,
    val capability: String,
    val method: String?,
    val outcome: String,
    val metadata: String?,
)

@Entity(tableName = "pending_events")
data class PendingEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val webAppId: String,
    val event: String,
    val payloadJson: String,
    val timestamp: Long,
)

/**
 * The launch history behind the home screen's recents dock: one row per app opened from home (a web app or an
 * Android activity), newest first, trimmed to [KEEP]. Removed in 14 -> 15 with the HTML canvas and back in 15 -> 16
 * for the native dock.
 */
@Entity(tableName = "recent_launches")
data class RecentLaunchEntity(
    @PrimaryKey val key: String,
    val kind: String,
    val webAppId: String?,
    val packageName: String?,
    val activityName: String?,
    val label: String,
    val launchedAt: Long,
) {
    companion object {
        const val KIND_WEB = "web"
        const val KIND_NATIVE = "native"
        const val KEEP = 8

        fun webKey(webAppId: String) = "web:$webAppId"
        fun nativeKey(packageName: String, activityName: String) = "native:$packageName/$activityName"
    }
}
