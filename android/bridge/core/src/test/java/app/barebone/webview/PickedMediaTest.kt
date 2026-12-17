package app.barebone.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PickedMediaTest {
    @Before fun reset() = PickedMedia.clearAll()

    private fun token(url: String) = url.removePrefix("/" + PickedMedia.PATH_PREFIX)

    @Test fun registeredPickResolvesForItsApp() {
        val url = PickedMedia.register("a", "content://x/1", "image/png")
        assertEquals("/_barebone/v1/picked/", url.substring(0, url.length - 32))
        assertEquals(PickedMedia.Entry("content://x/1", "image/png"), PickedMedia.lookup("a", token(url)))
    }

    @Test fun tokensAreUnique() {
        assertNotEquals(PickedMedia.register("a", "u", "m"), PickedMedia.register("a", "u", "m"))
    }

    @Test fun anotherAppCannotUseTheToken() {
        val t = token(PickedMedia.register("a", "content://x/1", "image/png"))
        assertNull(PickedMedia.lookup("b", t))
        assertNull(PickedMedia.lookup(null, t))
    }

    @Test fun malformedOrUnknownTokensFail() {
        PickedMedia.register("a", "content://x/1", "image/png")
        assertNull(PickedMedia.lookup("a", "../x"))
        assertNull(PickedMedia.lookup("a", "0".repeat(32)))
    }

    @Test fun clearForgetsTheApp() {
        val t = token(PickedMedia.register("a", "u", "m"))
        PickedMedia.clear("a")
        assertNull(PickedMedia.lookup("a", t))
    }

    @Test fun oldestPickIsDroppedPastTheCap() {
        val first = token(PickedMedia.register("a", "u0", "m"))
        repeat(PickedMedia.MAX_PER_APP) { PickedMedia.register("a", "u", "m") }
        assertNull(PickedMedia.lookup("a", first))
    }

    @Test fun pickAllowsMediaOnly() {
        listOf("image/*", "video/*", "audio/*", "image/png", " Video/MP4 ", "audio/mpeg").forEach {
            assertTrue(it, PickedMedia.isPickMime(it))
        }
        listOf("*/*", "", "text/html", "image/svg+xml", "application/octet-stream", "image/*;x=1", "text/*", "image/")
            .forEach { assertFalse(it, PickedMedia.isPickMime(it)) }
    }

    @Test fun servesOnlyConcreteMediaExceptSvg() {
        assertTrue(PickedMedia.isServableMime("image/png"))
        assertTrue(PickedMedia.isServableMime("video/mp4; codecs=avc1"))
        listOf("text/html", "image/svg+xml", "application/octet-stream", "*/*", "image/*", "")
            .forEach { assertFalse(it, PickedMedia.isServableMime(it)) }
    }
}
