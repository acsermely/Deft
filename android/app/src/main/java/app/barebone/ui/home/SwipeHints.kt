package app.barebone.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos

private const val PULSES = 3f
private const val PULSE_MS = 850

/**
 * What a swipe up or to the right on the home screen, which has nothing there, shows for a moment: where the search sheet is (above) and where all apps are (to
 * the right). Each new value of [shown] plays it once; 0 takes it away. It never takes a touch.
 */
@Composable
fun SwipeHints(shown: Int, modifier: Modifier = Modifier) {
    val fade = remember { Animatable(0f) }
    val phase = remember { Animatable(0f) }
    LaunchedEffect(shown) {
        if (shown == 0) {
            fade.animateTo(0f, tween(120))
            return@LaunchedEffect
        }
        phase.snapTo(0f)
        coroutineScope {
            launch { phase.animateTo(PULSES, tween((PULSES * PULSE_MS).toInt(), easing = LinearEasing)) }
            fade.animateTo(1f, tween(220))
            // Timed apart from the pulses: with animations turned off in Android the hints still stay long enough to read.
            delay((PULSES * PULSE_MS).toLong() - 220)
            fade.animateTo(0f, tween(450))
        }
    }
    // 0..1..0 once per pulse: how bright a chevron is and how far it has moved the way it points.
    val pulse = { (0.5f - 0.5f * cos(2 * PI * phase.value)).toFloat() }
    Box(modifier.fillMaxSize().graphicsLayer { alpha = 0.6f * fade.value }) {
        Column(
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Chevron(up = true, pulse)
            Text("Search", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
        }
        Row(
            Modifier.align(Alignment.CenterEnd).padding(end = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Apps", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
            Chevron(up = false, pulse)
        }
    }
}

@Composable
private fun Chevron(up: Boolean, pulse: () -> Float) {
    val color = MaterialTheme.colorScheme.onBackground
    Canvas(
        Modifier.size(if (up) 18.dp else 9.dp, if (up) 9.dp else 18.dp).graphicsLayer {
            val p = pulse()
            alpha = 0.3f + 0.7f * p
            if (up) translationY = -5.dp.toPx() * p else translationX = 5.dp.toPx() * p
        },
    ) {
        val (a, tip, b) = if (up) {
            Triple(Offset(0f, size.height), Offset(size.width / 2, 0f), Offset(size.width, size.height))
        } else {
            Triple(Offset.Zero, Offset(size.width, size.height / 2), Offset(0f, size.height))
        }
        val path = Path().apply { moveTo(a.x, a.y); lineTo(tip.x, tip.y); lineTo(b.x, b.y) }
        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
