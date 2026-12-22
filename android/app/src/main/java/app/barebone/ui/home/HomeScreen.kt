package app.barebone.ui.home

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

@Composable
fun HomeScreen(
    recents: List<Launchable>,
    onOpen: (Launchable) -> Unit,
    onAskAi: () -> Unit,
    onDictate: () -> Unit,
    chromeModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
    peekEnabled: Boolean = true,
    hints: Int = 0,
    onPeekDelta: (Float) -> Unit = {},
    onSwipeRight: () -> Unit = {},
    onPeekEnd: () -> Unit = {},
    onPeekCancel: () -> Unit = {},
) {
    val enabled by rememberUpdatedState(peekEnabled)
    val delta by rememberUpdatedState(onPeekDelta)
    val right by rememberUpdatedState(onSwipeRight)
    val end by rememberUpdatedState(onPeekEnd)
    val cancel by rememberUpdatedState(onPeekCancel)
    Box(modifier.fillMaxSize()) {
        DotWallpaper(Modifier.fillMaxSize())
        // The empty page behind the chrome: a vertical drag anywhere on it is the search pull (down)
        // or the hints (up). The chrome below has its own detector for drags that start on it.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectHomePeekGestures(
                        enabled = { enabled },
                        onPeekDelta = { delta(it) },
                        onSwipeRight = { right() },
                        onPeekEnd = { end() },
                        onPeekCancel = { cancel() },
                    )
                },
        )
        Column(
            chromeModifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.Bottom,
        ) {
            WidgetRow(modifier = Modifier.fillMaxWidth())
            RecentsDock(items = recents, onOpen = onOpen, modifier = Modifier.fillMaxWidth())
            HarnessBar(onAsk = onAskAi, onMic = onDictate, modifier = Modifier.fillMaxWidth())
        }
        SwipeHints(hints)
    }
}

/**
 * Leaves sideways moves to the HorizontalPager: a gesture whose first move past slop is more
 * horizontal than vertical is only watched, never consumed. To the right there is no page, so [onSwipeRight] is told
 * once the finger went far enough. Vertical past slop is consumed and reported as deltas.
 */
private suspend fun PointerInputScope.detectHomePeekGestures(
    enabled: () -> Boolean,
    onPeekDelta: (Float) -> Unit,
    onSwipeRight: () -> Unit,
    onPeekEnd: () -> Unit,
    onPeekCancel: () -> Unit,
) {
    val slop = viewConfiguration.touchSlop
    val rightCommit = 64.dp.toPx()
    awaitEachGesture {
        var down = awaitPointerEvent().changes.firstOrNull { it.changedToDown() && !it.isConsumed }
        while (down == null) {
            down = awaitPointerEvent().changes.firstOrNull { it.changedToDown() && !it.isConsumed }
        }
        if (!enabled()) return@awaitEachGesture
        val pointerId = down.id
        val start = down.position
        var lastY = start.y
        var peeking = false
        var sideways = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == pointerId } ?: run {
                    if (peeking) onPeekCancel()
                    return@awaitEachGesture
                }
                if (!change.pressed) {
                    if (peeking) {
                        change.consume()
                        onPeekEnd()
                    }
                    return@awaitEachGesture
                }
                if (sideways) {
                    if (change.position.x - start.x < rightCommit) continue
                    onSwipeRight()
                    return@awaitEachGesture
                }
                if (!peeking) {
                    val fromStart = change.position - start
                    if (abs(fromStart.x) < slop && abs(fromStart.y) < slop) continue
                    if (abs(fromStart.x) > abs(fromStart.y)) {
                        if (fromStart.x < 0f) return@awaitEachGesture
                        sideways = true
                        continue
                    }
                    peeking = true
                }
                val dy = change.position.y - lastY
                lastY = change.position.y
                change.consume()
                onPeekDelta(dy)
            }
        } catch (e: CancellationException) {
            if (peeking) onPeekCancel()
            throw e
        }
    }
}
