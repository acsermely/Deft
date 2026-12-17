package app.barebone.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A scheduled alarm (`alarms.*`). The table lives in the launcher's database; the alarms module reads and writes it through [app.barebone.bridge.HostRepository]. */
@Entity(tableName = "alarms")
data class AlarmEntity(
    @PrimaryKey val id: String,
    val webAppId: String,
    val triggerAt: Long,
    val title: String,
    val body: String,
    val url: String?,
)
