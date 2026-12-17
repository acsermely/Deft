package app.barebone.alarms

import android.content.Context
import app.barebone.data.AlarmEntity

/**
 * The `alarms` group's scheduler, for the launcher's own alarms (the agent's `alarms.schedule` tool) and for
 * uninstall. Set by the group when the build contains it; null without it, and then there are no alarms to arm.
 */
object AlarmArming {
    /** Arms [AlarmEntity] with the system; true when it is exact. */
    @Volatile
    var schedule: ((Context, AlarmEntity) -> Boolean)? = null

    /** Disarms the alarm with this id. */
    @Volatile
    var cancel: ((Context, String) -> Unit)? = null
}
