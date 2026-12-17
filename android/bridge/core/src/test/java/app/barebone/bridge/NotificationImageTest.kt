package app.barebone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationImageTest {
    @Test
    fun smallPicturesAreNotSampled() {
        assertEquals(1, NotificationImage.sampleSize(800, 600))
        assertEquals(1, NotificationImage.sampleSize(1024, 1024))
    }

    @Test
    fun sampleBringsTheLongerSideToTheLimit() {
        assertEquals(2, NotificationImage.sampleSize(2000, 1000))
        assertEquals(4, NotificationImage.sampleSize(4000, 300))
        val s = NotificationImage.sampleSize(5000, 5000)
        assertTrue(5000 / s <= NotificationImage.MAX_PX)
        assertTrue(s and (s - 1) == 0)
    }

    @Test
    fun absurdHeadersAreRefused() {
        assertTrue(NotificationImage.acceptable(4000, 4000))
        assertFalse(NotificationImage.acceptable(0, 100))
        assertFalse(NotificationImage.acceptable(20_000, 10))
        assertFalse(NotificationImage.acceptable(10_000, 10_000))
    }
}
