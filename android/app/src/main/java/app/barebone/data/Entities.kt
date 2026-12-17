package app.barebone.data

import androidx.room.ColumnInfo
import androidx.room.Entity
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

@Entity(tableName = "usage_log")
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
