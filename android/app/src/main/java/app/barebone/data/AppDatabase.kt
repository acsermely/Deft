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
    ],
    version = 15,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun webApps(): WebAppDao
    abstract fun grants(): GrantDao
    abstract fun usageLog(): UsageLogDao
    abstract fun pendingEvents(): PendingEventDao
    abstract fun alarms(): AlarmDao
    abstract fun toolConsent(): ToolConsentDao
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
