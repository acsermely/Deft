package app.barebone.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.hypot

/** The brand's dot grid behind the home page: strongest above the middle, gone before the dock. */
@Composable
fun DotWallpaper(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onBackground
    Box(
        modifier.drawWithCache {
            val rings = DotGrid.rings(size, DotGrid.STEP.toPx())
            val width = DotGrid.DOT.toPx()
            onDrawBehind {
                rings.forEachIndexed { i, dots ->
                    val alpha = DotGrid.MAX_ALPHA * (i + 1) / DotGrid.RINGS
                    drawPoints(dots, PointMode.Points, color, width, StrokeCap.Round, alpha = alpha)
                }
            }
        },
    )
}

// Size, spacing, strength and fade are measured from the phone picture on the landing page (web/src/lib/components/PhoneMock.svelte).
object DotGrid {
    val STEP = 31.3.dp
    val DOT = 4.5.dp

    /** Dots of one strength are drawn in one call, so the whole grid is this many calls, not hundreds. */
    const val RINGS = 32
    const val MAX_ALPHA = 0.207f
    private const val CENTER_Y = 0.36f
    private const val REACH = 0.62f

    /** The dots of a [step] grid that show, faintest ring first. The strength falls evenly from the centre to zero. */
    fun rings(size: Size, step: Float): List<List<Offset>> {
        val rings = List(RINGS) { mutableListOf<Offset>() }
        if (size.isEmpty() || step <= 0f) return rings
        val cx = size.width / 2
        val cy = size.height * CENTER_Y
        val reach = hypot(cx, size.height - cy) * REACH
        // Centred, so the margins left and right are equal.
        var x = (size.width % step) / 2
        while (x <= size.width) {
            var y = step / 2
            while (y <= size.height) {
                val ring = ceil((1f - hypot(x - cx, y - cy) / reach) * RINGS).toInt()
                if (ring > 0) rings[ring.coerceAtMost(RINGS) - 1] += Offset(x, y)
                y += step
            }
            x += step
        }
        return rings
    }
}
