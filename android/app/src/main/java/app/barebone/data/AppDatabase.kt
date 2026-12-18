package app.barebone.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        WebAppEntity::class,
        GrantEntity::class,
        UsageLogEntity::class,
        PendingEventEntity::class,
        AlarmEntity::class,
        ToolConsentEntity::class,
        RecentLaunchEntity::class,
    ],
    version = 17,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun webApps(): WebAppDao
    abstract fun grants(): GrantDao
    abstract fun usageLog(): UsageLogDao
    abstract fun pendingEvents(): PendingEventDao
    abstract fun alarms(): AlarmDao
    abstract fun toolConsent(): ToolConsentDao
    abstract fun recentLaunches(): RecentLaunchDao
}

/** 12 -> 13: installed websites (scope, colours, display, `barebone` member, icon, last manifest check). */
val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        for (col in listOf("scope", "themeColor", "backgroundColor", "display", "bareboneJson", "iconUrl")) {
            db.execSQL("ALTER TABLE web_apps ADD COLUMN $col TEXT")
        }
        db.execSQL("ALTER TABLE web_apps ADD COLUMN manifestCheckedAt INTEGER")
    }
}

/**
 * 13 -> 14: network declarations, embeds, user servers, the "Block network" switch and the network log are gone.
 * The agent-tool consent rows that shared `network_consent` move to `tool_consent`; everything else there is dropped.
 */
val MIGRATION_13_14 = object : androidx.room.migration.Migration(13, 14) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS tool_consent (webAppId TEXT NOT NULL, `key` TEXT NOT NULL, source TEXT NOT NULL, " +
                "PRIMARY KEY(webAppId, `key`, source))",
        )
        db.execSQL(
            "INSERT OR REPLACE INTO tool_consent (webAppId, `key`, source) " +
                "SELECT webAppId, origin, source FROM network_consent WHERE source IN ('tool', 'tools-off')",
        )
        db.execSQL("DROP TABLE IF EXISTS network_consent")
        db.execSQL("DROP TABLE IF EXISTS network_log")
    }
}

/** 14 -> 15: the launch history (`recent_launches`) fed only the old HTML home canvas. */
val MIGRATION_14_15 = object : androidx.room.migration.Migration(14, 15) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS recent_launches")
    }
}

// DEVICE-UNCHECKED (room 15-16): the statement matches Room's generated one for RecentLaunchEntity. Check: install
// over a build with database version 15 (apps installed), open home, and the apps, grants and a new dock entry are
// there with no Room schema crash in logcat.
/**
 * 15 -> 16: the launch history is back for the native home's recents dock. A new table, so nothing to carry over;
 * the statement is the one Room generates for [RecentLaunchEntity], so the schema check passes.
 */
val MIGRATION_15_16 = object : androidx.room.migration.Migration(15, 16) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(CREATE_RECENT_LAUNCHES)
    }
}

/**
 * 16 -> 17: indices for usage_log's reads (see [UsageLogEntity]). The names and columns are Room's own, so the schema
 * check passes. Existing rows are not touched; the first daily prune trims them.
 */
// DEVICE-UNCHECKED (room 16-17): install over a build with database version 16 that has a large usage log, open the
// app, and check the dashboard audit log and special-access review open with no Room schema crash in logcat.
val MIGRATION_16_17 = object : androidx.room.migration.Migration(16, 17) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_log_webAppId_method_timestamp` ON `usage_log` (`webAppId`, `method`, `timestamp`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_log_webAppId_capability_outcome_timestamp` ON `usage_log` (`webAppId`, `capability`, `outcome`, `timestamp`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_log_timestamp` ON `usage_log` (`timestamp`)")
    }
}

internal const val CREATE_RECENT_LAUNCHES =
    "CREATE TABLE IF NOT EXISTS `recent_launches` (`key` TEXT NOT NULL, `kind` TEXT NOT NULL, `webAppId` TEXT, " +
        "`packageName` TEXT, `activityName` TEXT, `label` TEXT NOT NULL, `launchedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))"
