package app.barebone.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageLogRetentionTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    @Test
    fun neverPrunedIsDue() {
        assertTrue(UsageLogRetention.isDue(0L, now))
    }

    @Test
    fun pruneWaitsADay() {
        assertFalse(UsageLogRetention.isDue(now - day / 2, now))
        assertTrue(UsageLogRetention.isDue(now - day, now))
    }

    @Test
    fun clockSetBackIsDue() {
        assertTrue(UsageLogRetention.isDue(now + day, now))
    }

    @Test
    fun windowsAreThirtyDaysAndAnHour() {
        assertEquals(now - 30 * day, UsageLogRetention.ageCutoff(now))
        assertEquals(now - 60 * 60 * 1000L, UsageLogRetention.protectedSince(now))
    }
}
