package app.barebone.data

/**
 * How long `usage_log` rows are kept: 30 days, and at most [KEEP_ROWS] newest rows. Pruning runs at most once a day,
 * from app start off the main thread, never per insert, so a busy app does not pay for it on every bridge call.
 * The age window is shorter than the special-access review's 90-day "last use"; [AppDatabase]'s DAO keeps the newest
 * successful row per app and capability for that reason.
 */
object UsageLogRetention {
    const val KEEP_DAYS = 30L
    const val KEEP_ROWS = 20_000
    const val PREF_FILE = "usage_log"
    const val PREF_PRUNED_AT = "pruned_at"

    private const val HOUR_MS = 60L * 60 * 1000
    private const val DAY_MS = 24L * HOUR_MS

    /** Rows older than this are deleted (unless they are the last successful use of their app and capability). */
    fun ageCutoff(now: Long): Long = now - KEEP_DAYS * DAY_MS

    /** Rows newer than this are never deleted: the hourly background limit counts them. */
    fun protectedSince(now: Long): Long = now - HOUR_MS

    /** True once a day has passed since the last prune; a clock set back also counts as due. */
    fun isDue(prunedAt: Long, now: Long): Boolean = prunedAt == 0L || now < prunedAt || now - prunedAt >= DAY_MS
}
