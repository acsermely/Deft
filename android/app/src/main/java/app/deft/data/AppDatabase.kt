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
    version = 12,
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
