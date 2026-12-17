package app.barebone.bridge

object UsageSpec {
    /** A usage window may be at most this long; Android keeps about a year of usage history. */
    const val MAX_USAGE_RANGE_MS = 366L * 24 * 60 * 60 * 1000

    /**
     * Epoch milliseconds for `android.usage.stats`: both ends present, `sinceMs` not negative, `untilMs`
     * after it, and the window no longer than [MAX_USAGE_RANGE_MS]. Null when the window is refused.
     */
    fun usageRange(sinceText: String?, untilText: String?): Pair<Long, Long>? {
        val since = sinceText?.toLongOrNull() ?: return null
        val until = untilText?.toLongOrNull() ?: return null
        if (since < 0 || until <= since) return null
        if (until - since > MAX_USAGE_RANGE_MS) return null
        return since to until
    }
}
