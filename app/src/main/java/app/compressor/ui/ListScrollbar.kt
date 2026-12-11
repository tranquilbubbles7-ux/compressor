package app.compressor.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private val THUMB_HEIGHT = 56.dp

/** How far a list is scrolled, estimated from its visible items. [unit] is the height in pixels of weight 1. */
private class ScrollPosition(val unit: Float, val max: Float, val fraction: Float)

/**
 * A scroll bar that can be used: press anywhere on it to jump there, hold and drag to scroll through the whole list.
 * [weights] are the items' heights relative to each other, as the list only measures the ones on screen.
 */
@Composable
fun ListScrollbar(state: LazyListState, weights: List<Float>, modifier: Modifier = Modifier) {
    val starts = remember(weights) { weights.runningFold(0f, Float::plus) } // each item's start, then the total
    Scrollbar(
        state, starts, modifier,
        measure = {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty() || info.totalItemsCount != weights.size) return@Scrollbar null
            val unit = visible.sumOf { it.size + info.mainAxisItemSpacing }.toFloat() / visible.sumOf { weights[it.index].toDouble() }.toFloat()
            val first = visible.first()
            position(state, unit, starts.last() * unit + info.beforeContentPadding + info.afterContentPadding - info.viewportSize.height, starts[first.index] * unit - first.offset)
        },
        scrollTo = { h ->
            val target = h.fraction * h.max / h.unit
            val index = starts.binarySearch(target).let { if (it >= 0) it else -it - 2 }.coerceIn(0, weights.lastIndex)
            when {
                h.fraction <= 0f -> state.scrollToItem(0)
                h.fraction >= 1f -> state.scrollToItem(weights.lastIndex, 1_000_000) // stops at the end
                else -> state.scrollToItem(index, ((target - starts[index]) * h.unit).roundToInt())
            }
        },
    )
}

/** The same for a grid of equally high cells. It lies over the cells, so it is only there while scrolling and shortly after. */
@Composable
fun GridScrollbar(state: LazyGridState, columns: Int, modifier: Modifier = Modifier) {
    Scrollbar(
        state, columns, modifier, overlay = true,
        measure = {
            val info = state.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull() ?: return@Scrollbar null
            val row = (first.size.height + info.mainAxisItemSpacing).toFloat()
            val rows = (info.totalItemsCount + columns - 1) / columns
            position(state, row, rows * row - info.mainAxisItemSpacing + info.beforeContentPadding + info.afterContentPadding - info.viewportSize.height, first.index / columns * row - first.offset.y)
        },
        scrollTo = { h ->
            val target = h.fraction * h.max
            val row = (target / h.unit).toInt()
            state.scrollToItem((row * columns).coerceIn(0, (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)), (target - row * h.unit).roundToInt())
        },
    )
}

/** null if everything fits on the screen. */
private fun position(state: ScrollableState, unit: Float, max: Float, scrolled: Float): ScrollPosition? {
    if (!state.canScrollForward && !state.canScrollBackward) return null
    val end = max.coerceAtLeast(1f)
    return ScrollPosition(unit, end, if (!state.canScrollBackward) 0f else if (!state.canScrollForward) 1f else (scrolled / end).coerceIn(0f, 1f))
}

/** [key] stands for what [measure] and [scrollTo] depend on besides [state]. With [overlay] only the thumb can be touched. */
@Composable
private fun Scrollbar(
    state: ScrollableState,
    key: Any,
    modifier: Modifier,
    overlay: Boolean = false,
    measure: () -> ScrollPosition?,
    scrollTo: suspend (ScrollPosition) -> Unit,
) {
    val position by remember(state, key) { derivedStateOf(measure) }
    val scrollable by remember(state, key) { derivedStateOf { position != null } }
    if (!scrollable) return

    // While held, the thumb follows the finger and the list follows the thumb.
    var held by remember(state, key) { mutableStateOf<ScrollPosition?>(null) }
    var trackHeight by remember { mutableIntStateOf(0) }
    LaunchedEffect(state, key) { snapshotFlow { held }.collectLatest { if (it != null) scrollTo(it) } }

    var shown by remember(state) { mutableStateOf(true) }
    val moving = held != null || state.isScrollInProgress
    if (overlay) LaunchedEffect(state, moving) {
        if (!moving) delay(1000)
        shown = moving
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) 100 else 300), label = "scroll bar")
    if (overlay && alpha == 0f) return

    var track by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var thumbPlace by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val touch = Modifier.pointerInput(state, key) {
        val thumb = THUMB_HEIGHT.toPx()
        /** Where a touch is on the track. */
        fun y(p: Offset): Float = if (overlay) track?.let { t -> thumbPlace?.let { t.localPositionOf(it, p).y } } ?: p.y else p.y
        awaitEachGesture {
            val down = awaitFirstDown()
            val from = position ?: return@awaitEachGesture
            val travel = (trackHeight - thumb).coerceAtLeast(1f)
            val top = from.fraction * travel
            // Held by the thumb, it stays under the finger where it was grabbed; elsewhere it jumps to the finger.
            val start = y(down.position)
            val grab = if (start in top..(top + thumb)) start - top else thumb / 2
            fun hold(y: Float) { held = ScrollPosition(from.unit, from.max, ((y - grab) / travel).coerceIn(0f, 1f)) }
            down.consume()
            try {
                hold(start)
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                    hold(y(change.position))
                }
            } finally {
                held = null
            }
        }
    }

    Box(
        modifier
            .fillMaxHeight()
            .width(28.dp)
            .onSizeChanged { trackHeight = it.height }
            .semantics { contentDescription = "Scroll bar" }
            .onGloballyPositioned { track = it }
            .graphicsLayer { this.alpha = if (overlay) alpha else 1f }
            .then(if (overlay) Modifier else touch),
    ) {
        if (!overlay) Box(Modifier.align(Alignment.Center).fillMaxHeight().width(4.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape))
        Box(
            Modifier
                .offset {
                    val fraction = (held ?: position)?.fraction ?: 0f
                    IntOffset(0, (fraction * (trackHeight - THUMB_HEIGHT.toPx()).coerceAtLeast(0f)).roundToInt())
                }
                .size(28.dp, THUMB_HEIGHT)
                .onGloballyPositioned { thumbPlace = it }
                .then(if (overlay) touch else Modifier)
                .systemGestureExclusion(), // grabbing it at the screen's edge isn't a "back" swipe
            contentAlignment = Alignment.Center,
        ) {
            val active = held != null
            Box(
                Modifier.fillMaxHeight().width(if (active) 12.dp else 8.dp)
                    .background(if (active) MaterialTheme.colorScheme.primary else if (overlay) Color.White else MaterialTheme.colorScheme.outline, CircleShape)
                    .then(if (overlay) Modifier.border(1.dp, Color.Black.copy(alpha = 0.5f), CircleShape) else Modifier), // to be seen on light photos
            )
        }
    }
}
