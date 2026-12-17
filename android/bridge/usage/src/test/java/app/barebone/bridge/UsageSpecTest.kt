package app.barebone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of UsageSpecTest about capabilities only the full build has. */
class UsageSpecTest {
    @Test
    fun usageRangeNeedsBothEndsInOrder() {
        assertEquals(1000L to 2000L, UsageSpec.usageRange("1000", "2000"))
        assertEquals(0L to 1L, UsageSpec.usageRange("0", "1"))
        assertNull(UsageSpec.usageRange(null, "2000"))
        assertNull(UsageSpec.usageRange("1000", null))
        assertNull(UsageSpec.usageRange("2000", "2000"))
        assertNull(UsageSpec.usageRange("2000", "1000"))
        assertNull(UsageSpec.usageRange("-1", "1000"))
        assertNull(UsageSpec.usageRange("soon", "later"))
    }

    @Test
    fun usageRangeIsCapped() {
        val day = 24L * 60 * 60 * 1000
        assertEquals(0L to 366 * day, UsageSpec.usageRange("0", (366 * day).toString()))
        assertNull(UsageSpec.usageRange("0", (366 * day + 1).toString()))
    }
}
