package app.deft.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        WebAppEntity::class,
        GrantEntity::class,
        UsageLogEntity::class,
        PendingEventEntity::class,
        RecentLaunchEntity::class,
        AlarmEntity::class,
        NetworkConsentEntity::class,
        NetworkLogEntity::class,
    ],
    version = 13,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun webApps(): WebAppDao
    abstract fun grants(): GrantDao
    abstract fun usageLog(): UsageLogDao
    abstract fun pendingEvents(): PendingEventDao
    abstract fun recentLaunches(): RecentLaunchDao
    abstract fun alarms(): AlarmDao
    abstract fun networkConsent(): NetworkConsentDao
    abstract fun networkLog(): NetworkLogDao
}

/** 12 -> 13: installed websites (scope, colours, display, `deft` member, icon, last manifest check). */
val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        for (col in listOf("scope", "themeColor", "backgroundColor", "display", "deftJson", "iconUrl")) {
            db.execSQL("ALTER TABLE web_apps ADD COLUMN $col TEXT")
        }
        db.execSQL("ALTER TABLE web_apps ADD COLUMN manifestCheckedAt INTEGER")
    }
}
