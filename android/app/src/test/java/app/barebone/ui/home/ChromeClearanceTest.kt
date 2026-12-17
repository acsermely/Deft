package app.barebone.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class ChromeClearanceTest {
    @Test
    fun convertsDevicePxToDpRoundingUp() {
        assertEquals(0, ChromeClearance.dp(0, 2.625f))
        assertEquals(0, ChromeClearance.dp(500, 0f))
        assertEquals(200, ChromeClearance.dp(525, 2.625f))
        assertEquals(201, ChromeClearance.dp(526, 2.625f))
        assertEquals(240, ChromeClearance.dp(240, 1f))
    }

    @Test
    fun floatNoiseDoesNotAddADp() {
        // 7 / 2.333333f is a hair over 3: the small tolerance keeps it at 3 instead of rounding up to 4.
        assertEquals(3, ChromeClearance.dp(7, 2.333333f))
    }
}
