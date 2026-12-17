package app.barebone.registry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteIconTest {
    @Test
    fun refusesHugeOrEmptyHeaders() {
        assertTrue(SiteIcon.acceptable(512, 512))
        assertTrue(SiteIcon.acceptable(4096, 4096))
        assertFalse(SiteIcon.acceptable(4097, 4096))
        assertFalse(SiteIcon.acceptable(60_000, 60_000))
        assertFalse(SiteIcon.acceptable(100_000, 1))
        assertFalse(SiteIcon.acceptable(0, 0))
        assertFalse(SiteIcon.acceptable(-1, 512))
    }

    @Test
    fun samplesDownToNearTheStoredSize() {
        assertEquals(1, SiteIcon.sampleSize(192, 192))
        assertEquals(1, SiteIcon.sampleSize(383, 383))
        assertEquals(2, SiteIcon.sampleSize(384, 384))
        assertEquals(2, SiteIcon.sampleSize(512, 512))
        assertEquals(16, SiteIcon.sampleSize(4096, 4096))
        // The short side decides, so a wide banner keeps enough height.
        assertEquals(1, SiteIcon.sampleSize(4096, 200))
    }
}
