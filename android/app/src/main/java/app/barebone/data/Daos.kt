package app.barebone.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WebAppDao {
    @Query("SELECT * FROM web_apps ORDER BY name")
    fun observeAll(): Flow<List<WebAppEntity>>

    @Query("SELECT * FROM web_apps ORDER BY name")
    suspend fun all(): List<WebAppEntity>

    @Query("SELECT * FROM web_apps WHERE id = :id")
    suspend fun get(id: String): WebAppEntity?

    @Query("SELECT * FROM web_apps WHERE origin = :origin LIMIT 1")
    suspend fun byOrigin(origin: String): WebAppEntity?

    @Query("SELECT * FROM web_apps WHERE workspaceSlug = :slug LIMIT 1")
    suspend fun bySlug(slug: String): WebAppEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(app: WebAppEntity)

    @Query("DELETE FROM web_apps WHERE id = :id")
    suspend fun delete(id: String)

    /** Column updates of an installed website: a row deleted meanwhile stays deleted (0 rows). */
    @Query("UPDATE web_apps SET manifestCheckedAt = :at WHERE id = :id AND tier = :tier")
    suspend fun setManifestCheckedAt(id: String, tier: String, at: Long): Int

    @Query(
        "UPDATE web_apps SET name = :name, startUrl = :startUrl, manifestUrl = :manifestUrl, " +
            "requiredCapabilitiesJson = :requiredCapabilitiesJson, scope = :scope, themeColor = :themeColor, " +
            "backgroundColor = :backgroundColor, display = :display, bareboneJson = :bareboneJson, iconUrl = :iconUrl, " +
            "manifestCheckedAt = :at WHERE id = :id AND tier = :tier",
    )
    suspend fun updateWebsiteManifest(
        id: String,
        tier: String,
        name: String,
        startUrl: String,
        manifestUrl: String,
        requiredCapabilitiesJson: String,
        scope: String?,
        themeColor: String?,
        backgroundColor: String?,
        display: String?,
        bareboneJson: String?,
        iconUrl: String?,
        at: Long,
    ): Int
}

@Dao
interface GrantDao {
    @Query("SELECT * FROM grants WHERE webAppId = :webAppId")
    fun observeForApp(webAppId: String): Flow<List<GrantEntity>>

    @Query("SELECT * FROM grants")
    fun observeAll(): Flow<List<GrantEntity>>

    @Query("SELECT * FROM grants WHERE webAppId = :webAppId")
    suspend fun forApp(webAppId: String): List<GrantEntity>

    @Query("SELECT * FROM grants WHERE capability = :capability AND level != 'DENIED'")
    suspend fun holdersOf(capability: String): List<GrantEntity>

    @Query("SELECT * FROM grants WHERE webAppId = :webAppId AND capability = :capability")
    suspend fun get(webAppId: String, capability: String): GrantEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(grant: GrantEntity)

    @Query("UPDATE grants SET level = 'DENIED' WHERE webAppId = :webAppId AND capability = :capability")
    suspend fun deny(webAppId: String, capability: String)

    @Query("DELETE FROM grants WHERE webAppId = :webAppId AND capability = :capability")
    suspend fun delete(webAppId: String, capability: String)

    @Query("DELETE FROM grants WHERE webAppId = :webAppId")
    suspend fun deleteForApp(webAppId: String)

    @Query("SELECT * FROM grants WHERE level != 'DENIED'")
    suspend fun allGranted(): List<GrantEntity>

    /** "Keep" on the review reminder restarts the unused clock. */
    @Query("UPDATE grants SET grantedAt = :at WHERE webAppId = :webAppId AND capability = :capability")
    suspend fun touch(webAppId: String, capability: String, at: Long)
}

@Dao
interface ToolConsentDao {
    @Query("SELECT `key` FROM tool_consent WHERE webAppId = :webAppId AND source = :source ORDER BY rowid")
    suspend fun bySource(webAppId: String, source: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<ToolConsentEntity>)

    @Query("DELETE FROM tool_consent WHERE webAppId = :webAppId AND source = :source")
    suspend fun deleteSource(webAppId: String, source: String)

    @Query("DELETE FROM tool_consent WHERE webAppId = :webAppId")
    suspend fun deleteForApp(webAppId: String)
}

@Dao
interface UsageLogDao {
    @Query("SELECT * FROM usage_log ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<UsageLogEntity>>

    /** One app's newest rows, for its own activity page in Settings. */
    @Query("SELECT * FROM usage_log WHERE webAppId = :webAppId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recentForApp(webAppId: String, limit: Int): List<UsageLogEntity>

    @Insert
    suspend fun insert(row: UsageLogEntity)

    /** Last successful use of a capability by an app, for the special-access review. */
    @Query("SELECT MAX(timestamp) FROM usage_log WHERE webAppId = :webAppId AND capability = :capability AND outcome = 'ok'")
    suspend fun lastOk(webAppId: String, capability: String): Long?

    /** The app's recent rows for one method, e.g. `background.run`. */
    @Query("SELECT * FROM usage_log WHERE webAppId = :webAppId AND method = :method ORDER BY timestamp DESC LIMIT :limit")
    fun observeForMethod(webAppId: String, method: String, limit: Int): Flow<List<UsageLogEntity>>

    /** Start times are not stored, so the hourly limit counts finished runs. */
    @Query("SELECT timestamp FROM usage_log WHERE webAppId = :webAppId AND method = :method AND timestamp >= :since AND outcome IN (:outcomes)")
    suspend fun timestampsSince(webAppId: String, method: String, since: Long, outcomes: List<String>): List<Long>

    /**
     * Retention (see [UsageLogRetention]). Deletes rows older than [ageCutoff] or outside the newest [keep], but never
     * rows newer than [protectedSince] (the hourly background limit reads them) and never the newest successful row of
     * each app and capability: the special-access review's "last use" is 90 days, longer than the age window.
     */
    @Query(
        "DELETE FROM usage_log WHERE timestamp < :protectedSince " +
            "AND (timestamp < :ageCutoff OR id NOT IN (SELECT id FROM usage_log ORDER BY timestamp DESC, id DESC LIMIT :keep)) " +
            "AND NOT (outcome = 'ok' AND timestamp = (SELECT MAX(u.timestamp) FROM usage_log u " +
            "WHERE u.webAppId IS usage_log.webAppId AND u.capability = usage_log.capability AND u.outcome = 'ok'))",
    )
    suspend fun prune(ageCutoff: Long, protectedSince: Long, keep: Int): Int
}

@Dao
interface PendingEventDao {
    @Query("SELECT * FROM pending_events WHERE webAppId = :webAppId ORDER BY timestamp ASC")
    suspend fun forApp(webAppId: String): List<PendingEventEntity>

    @Insert
    suspend fun insert(row: PendingEventEntity): Long

    @Query("DELETE FROM pending_events WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM pending_events WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<Long>)

    @Query("DELETE FROM pending_events WHERE webAppId = :webAppId")
    suspend fun deleteForApp(webAppId: String)

    @Query(
        """
        DELETE FROM pending_events WHERE id IN (
            SELECT id FROM pending_events WHERE webAppId = :webAppId ORDER BY timestamp DESC LIMIT -1 OFFSET :keep
        )
        """,
    )
    suspend fun trim(webAppId: String, keep: Int)
}

@Dao
interface RecentLaunchDao {
    @Query("SELECT * FROM recent_launches ORDER BY launchedAt DESC LIMIT :limit")
    fun observe(limit: Int = 4): Flow<List<RecentLaunchEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: RecentLaunchEntity)

    @Query(
        """
        DELETE FROM recent_launches WHERE `key` NOT IN (
            SELECT `key` FROM recent_launches ORDER BY launchedAt DESC LIMIT :keep
        )
        """,
    )
    suspend fun trim(keep: Int)

    @Query("DELETE FROM recent_launches WHERE webAppId = :webAppId")
    suspend fun deleteWeb(webAppId: String)
}

@Dao
interface AlarmDao {
    @Query("SELECT * FROM alarms WHERE webAppId = :webAppId ORDER BY triggerAt ASC")
    suspend fun forApp(webAppId: String): List<AlarmEntity>

    @Query("SELECT * FROM alarms WHERE id = :id")
    suspend fun get(id: String): AlarmEntity?

    @Query("SELECT * FROM alarms ORDER BY triggerAt ASC")
    suspend fun all(): List<AlarmEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: AlarmEntity)

    @Query("DELETE FROM alarms WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM alarms WHERE webAppId = :webAppId")
    suspend fun deleteForApp(webAppId: String)
}
