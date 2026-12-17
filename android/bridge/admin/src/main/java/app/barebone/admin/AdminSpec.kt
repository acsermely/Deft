package app.barebone.admin

/** `android.admin.*` rules. Pure, unit tested. */
object AdminSpec {
    /** The shortest time between two `android.admin.lockNow` calls. */
    const val LOCK_MIN_INTERVAL_MS = 30_000L

    /**
     * Whether `android.admin.lockNow` may lock now, [lastMs] being the last lock (null: none yet). A clock
     * that went backwards allows it, so a time change never blocks locking for long.
     */
    fun lockAllowed(lastMs: Long?, nowMs: Long): Boolean =
        lastMs == null || nowMs < lastMs || nowMs - lastMs >= LOCK_MIN_INTERVAL_MS
}
