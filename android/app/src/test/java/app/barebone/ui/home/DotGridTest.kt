package app.barebone.ui.home

import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DotGridTest {
    private val screen = Size(1080f, 2340f)

    @Test
    fun theDotsFadeOutBeforeTheDock() {
        val rings = DotGrid.rings(screen, 88f)
        assertTrue(rings.takeLast(3).any { it.isNotEmpty() })
        assertTrue(rings.flatten().size in 100..400)
        assertTrue(rings.flatten().all { it.y < screen.height * 0.8f })
    }

    @Test
    fun theGridIsCentred() {
        val xs = DotGrid.rings(screen, 88f).flatten().map { it.x }
        assertEquals(xs.min(), screen.width - xs.max(), 0.5f)
    }

    @Test
    fun anEmptyScreenHasNoDots() = assertTrue(DotGrid.rings(Size.Zero, 88f).all { it.isEmpty() })
}
