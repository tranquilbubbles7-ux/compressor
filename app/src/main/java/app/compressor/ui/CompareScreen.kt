@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.compressor.ui

import android.app.Activity
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import app.compressor.FullFrames
import app.compressor.GifFrames
import app.compressor.ImageCompressor
import app.compressor.MediaEntry
import app.compressor.MediaKind
import app.compressor.formatSize
import app.compressor.formatPercent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Zoom/pan shared by both sides of a comparison so they always show the same spot. */
@Stable
class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var size: IntSize = IntSize.Zero
    /** Width/height of the picture, so panning stops at its edges instead of drifting into the letterbox. */
    var contentAspect: Float = 0f

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val c = centroid - Offset(size.width / 2f, size.height / 2f)
        val newScale = (scale * zoom).coerceIn(1f, 16f)
        val k = newScale / scale
        offset = clamp(c - (c - offset) * k + pan, newScale)
        scale = newScale
    }

    fun doubleTap(at: Offset) {
        if (scale > 1.05f) reset() else transform(at, Offset.Zero, 4f)
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    private fun clamp(o: Offset, s: Float): Offset {
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        var cw = w
        var ch = h
        if (contentAspect > 0f && w > 0f && h > 0f) {
            if (w / h > contentAspect) cw = h * contentAspect else ch = w / contentAspect
        }
        val mx = ((cw * s - w) / 2f).coerceAtLeast(0f)
        val my = ((ch * s - h) / 2f).coerceAtLeast(0f)
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
}

/** A shorter wait than Android's usual 300 ms, so a single tap still feels quick. */
private const val DOUBLE_TAP_MS = 200L

/**
 * Taps and double-taps, where a double-tap doesn't run [onTap] at all, so what it toggles stays as it was. [onTap]
 * therefore waits [DOUBLE_TAP_MS] for that second tap.
 */
internal suspend fun PointerInputScope.detectTapKeepingState(
    onTap: () -> Unit, onLongPress: ((Offset) -> Unit)? = null, onDoubleTap: (Offset) -> Unit,
) = coroutineScope {
    var waiting: Job? = null
    var second = false
    detectTapGestures(
        onLongPress = onLongPress,
        onPress = {
            second = waiting?.isActive == true
            if (second) waiting?.cancel()
        },
        onTap = { at ->
            if (second) onDoubleTap(at)
            else waiting = launch {
                delay(DOUBLE_TAP_MS)
                onTap()
            }
        },
    )
}

private fun Modifier.zoomInput(state: ZoomState, onTap: () -> Unit) = this
    .onSizeChanged { state.size = it }
    .pointerInput(state) { detectTransformGestures { c, pan, zoom, _ -> state.transform(c, pan, zoom) } }
    .pointerInput(state) { detectTapKeepingState(onTap) { state.doubleTap(it) } }

/** "4000×3000 → 2000×1500", once known. */
internal fun resolutionChange(entry: MediaEntry): String? =
    if (entry.originalWidth <= 0 || entry.outputWidth <= 0) null
    else "${entry.originalWidth}×${entry.originalHeight} → ${entry.outputWidth}×${entry.outputHeight}"

/**
 * Whether the bars and labels are showing, and how a tap on the picture changes that. [fade] goes from 1 to 0 as they
 * are hidden; they keep their place, so the picture doesn't move.
 */
private class Bars(val shown: Boolean, val fade: Float, val toggle: () -> Unit)

/** A bar that can be faded away. Its buttons don't work then: a tap there brings the bars back. */
@Composable
private fun Hideable(bars: Bars, content: @Composable () -> Unit) {
    Box {
        Box(Modifier.alpha(bars.fade)) { content() }
        if (!bars.shown) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { bars.toggle() } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompareScreen(entry: MediaEntry, onBack: () -> Unit) {
    var sideBySide by rememberSaveable { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val zoom = remember { ZoomState() }
    var shown by rememberSaveable { mutableStateOf(true) }
    val fade by animateFloatAsState(if (shown) 1f else 0f, label = "bars")
    // The tap code starts once and keeps the function it was given, so this one reads the current value itself.
    val bars = Bars(shown, fade, remember { { shown = !shown } })

    // Android's own status and navigation bars go away too.
    val view = LocalView.current
    DisposableEffect(shown) {
        val window = (view.context as? Activity)?.window
        val system = window?.let { WindowCompat.getInsetsController(it, view) }
        system?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (!shown) system?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { system?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // Turns black with the bars, so nothing shows where they were.
    Surface(color = lerp(Color.Black, MaterialTheme.colorScheme.surface, fade), contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Compact header: back, name + savings, view mode, help.
            Hideable(bars) { Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility).height(60.dp).padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(entry.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val gained = entry.savedBytes > 0
                    Text(
                        "${formatSize(entry.originalSize)} → ${formatSize(entry.compressedSize)}" +
                            if (gained) " · −${formatPercent(entry.savedPercent)}" else " · not smaller",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (gained) SavedColor else WarnAmber,
                        maxLines = 1,
                    )
                    resolutionChange(entry)?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                ModeButton(Icons.Filled.Compare, "Slider", selected = !sideBySide) { sideBySide = false }
                ModeButton(Icons.Filled.ViewAgenda, "Side by side", selected = sideBySide) { sideBySide = true }
                IconButton(onClick = { showHelp = true }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "Help") }
            } }
            // Black all the way down; the inset keeps content clear of the gesture bar without a visible bar.
            // A tap on the picture or around it hides or shows everything but the comparison.
            Box(
                Modifier.weight(1f).fillMaxWidth().background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures { bars.toggle() } }
                    .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility),
            ) {
                when (entry.kind) {
                    MediaKind.IMAGE -> ImageCompare(entry, sideBySide, zoom, bars)
                    MediaKind.VIDEO -> VideoCompare(entry, sideBySide, zoom, bars)
                    MediaKind.GIF -> GifCompare(entry, sideBySide, zoom, bars)
                }
                if (zoom.scale > 1.01f && bars.shown) {
                    Surface(
                        onClick = zoom::reset,
                        shape = RoundedCornerShape(50),
                        color = Color.Black.copy(alpha = 0.6f),
                        contentColor = Color.White,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    ) {
                        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(String.format(Locale.US, "%.1f×", zoom.scale), style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Filled.Close, "Reset zoom", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }

    if (showHelp) HelpDialog(entry, onDismiss = { showHelp = false })
}

@Composable
private fun ModeButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        colors = if (selected) {
            IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        } else {
            IconButtonDefaults.iconButtonColors()
        },
    ) { Icon(icon, label) }
}

@Composable
private fun HelpDialog(entry: MediaEntry, onDismiss: () -> Unit) {
    fun dims(w: Int, h: Int) = if (w > 0 && h > 0) " · ${w}×$h" else ""
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Got it") } },
        title = { Text("Comparing") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.name, fontWeight = FontWeight.SemiBold)
                entry.originalPath?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text("Original: ${formatSize(entry.originalSize)}${dims(entry.originalWidth, entry.originalHeight)}")
                Text("Compressed: ${formatSize(entry.compressedSize)}${dims(entry.outputWidth, entry.outputHeight)}")
                if (entry.savedBytes > 0) {
                    Text("Saved ${formatSize(entry.savedBytes)} (${formatPercent(entry.savedPercent)} smaller)", color = SavedColor)
                } else {
                    Text("Not smaller, not saved.", color = WarnAmber)
                }
                Spacer(Modifier.height(6.dp))
                HelpLine(Icons.Filled.Compare, "Slider: original left, compressed right")
                HelpLine(Icons.Filled.ViewAgenda, "Side by side")
                Text("• Pinch or double-tap to zoom")
                Text("• Tap to hide or show the bars")
                Text("• Tap 2.5× to reset zoom")
                if (entry.kind == MediaKind.VIDEO) {
                    Text("• Tap 1× for slow motion")
                    if (entry.audioConverted) Text("• Sound: the side that shows more. Side by side, long-press one.")
                }
            }
        },
    )
}

@Composable
private fun HelpLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(6.dp))
        Text(text)
    }
}

// ---------------------------------------------------------------- Images

@Composable
private fun ImageCompare(entry: MediaEntry, sideBySide: Boolean, zoom: ZoomState, bars: Bars) {
    val context = LocalContext.current
    var pair by remember(entry.id) { mutableStateOf<Pair<ImageBitmap, ImageBitmap>?>(null) }
    var error by remember(entry.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(entry.id, entry.outputFile) {
        try {
            pair = withContext(Dispatchers.IO) {
                // 4096px keeps both bitmaps drawable while leaving real pixels to zoom into.
                val a = ImageCompressor.decodeOriented(context, entry.originalSource(), 4096).asImageBitmap()
                val b = ImageCompressor.decodeOriented(context, Uri.fromFile(File(entry.outputFile!!)), 4096).asImageBitmap()
                a to b
            }
        } catch (t: Throwable) {
            error = t.message ?: "Could not load images"
        }
    }
    val p = pair
    if (p != null) zoom.contentAspect = p.first.width.toFloat() / p.first.height
    when {
        error != null -> Text(error!!, color = ErrorRed, modifier = Modifier.padding(16.dp))
        p == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        sideBySide -> SideBySide(
            zoom, p.first.width.toFloat() / p.first.height, bars,
            first = { ZoomedImage(p.first, zoom) },
            second = { ZoomedImage(p.second, zoom) },
        )
        else -> SliderCompare(zoom, bars) { divider ->
            ZoomedImage(p.first, zoom)
            Box(Modifier.fillMaxSize().drawWithContent { clipRect(left = size.width * divider) { this@drawWithContent.drawContent() } }) {
                ZoomedImage(p.second, zoom)
            }
        }
    }
}

/**
 * Both GIFs play in step by time (the compressed one may have fewer frames), with play/pause and a seek bar
 * to scrub through them together.
 */
@Composable
private fun GifCompare(entry: MediaEntry, sideBySide: Boolean, zoom: ZoomState, bars: Bars) {
    val context = LocalContext.current
    var pair by remember(entry.id) { mutableStateOf<Pair<GifFrames, GifFrames>?>(null) }
    var full by remember(entry.id) { mutableStateOf<Pair<FullFrames?, FullFrames?>?>(null) }
    var error by remember(entry.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(entry.id, entry.outputFile) {
        try {
            pair = withContext(Dispatchers.IO) {
                GifFrames.load(context, entry.originalSource(), 64L * 1024 * 1024) to
                    GifFrames.loadResult(context, File(entry.outputFile!!), 64L * 1024 * 1024)
            }
            full = withContext(Dispatchers.IO) {
                runCatching { FullFrames.gif(context, entry.originalSource()) }.getOrNull() to
                    runCatching { FullFrames.result(File(entry.outputFile!!)) }.getOrNull()
            }
        } catch (t: Throwable) {
            error = t.message ?: "Could not load GIFs"
        }
    }
    DisposableEffect(entry.id) {
        onDispose {
            pair?.let { (a, b) -> (a.frames + b.frames).forEach { it.recycle() } }
            full?.let { (a, b) -> a?.close(); b?.close() }
        }
    }
    val p = pair
    when {
        error != null -> Text(error!!, color = ErrorRed, modifier = Modifier.padding(16.dp))
        p == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else -> {
            val (a, b) = p
            val aImages = remember(a) { a.frames.map { it.asImageBitmap() } }
            val bImages = remember(b) { b.frames.map { it.asImageBitmap() } }
            val duration = a.durationMs.coerceAtLeast(1)
            var position by remember { mutableLongStateOf(0L) }
            var playing by remember { mutableStateOf(true) }
            var scrubbing by remember { mutableStateOf(false) }
            LaunchedEffect(playing, scrubbing) {
                if (!playing || scrubbing) return@LaunchedEffect
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    position = (position + (now - last) / 1_000_000) % duration
                    last = now
                }
            }
            val ia = a.frameAt(position).coerceIn(0, aImages.lastIndex)
            val ib = b.frameAt(position * b.durationMs / duration).coerceIn(0, bImages.lastIndex)
            val fa = fullOr(full?.first, ia, aImages.size, aImages[ia])
            val fb = fullOr(full?.second, ib, bImages.size, bImages[ib])
            val aspect = a.width.toFloat() / a.height
            zoom.contentAspect = aspect
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (sideBySide) {
                        SideBySide(zoom, aspect, bars, first = { ZoomedImage(fa, zoom) }, second = { ZoomedImage(fb, zoom) })
                    } else {
                        SliderCompare(zoom, bars) { divider ->
                            ZoomedImage(fa, zoom)
                            Box(Modifier.fillMaxSize().drawWithContent { clipRect(left = size.width * divider) { this@drawWithContent.drawContent() } }) {
                                ZoomedImage(fb, zoom)
                            }
                        }
                    }
                }
                Hideable(bars) { Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { playing = !playing }) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White)
                    }
                    ScrubBar(
                        fraction = (position.toFloat() / duration).coerceIn(0f, 1f),
                        onScrub = { scrubbing = true; position = (it * duration).toLong().coerceAtMost(duration - 1) },
                        onScrubEnd = { scrubbing = false },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        clock(position, millis = duration < 60_000),
                        color = Color.White, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                    )
                } }
            }
        }
    }
}

/**
 * Frame [index] of [source] at full size, else [scaled] (instant, but maybe much smaller) until it is made. The next
 * frame is made ahead, so playing shows full-size frames on time; while one is still coming, the frame before it stays.
 */
@Composable
internal fun fullOr(source: FullFrames?, index: Int, count: Int, scaled: ImageBitmap): ImageBitmap {
    var last by remember(source) { mutableStateOf<Pair<Int, ImageBitmap>?>(null) }
    LaunchedEffect(source, index) {
        val s = source ?: return@LaunchedEffect
        val b = withContext(s.dispatcher) { s.decode(index) } ?: return@LaunchedEffect
        last = index to b.asImageBitmap()
        if (count > 1) withContext(s.dispatcher) { s.decode((index + 1) % count) }
    }
    source?.cached(index)?.let { b -> return remember(b) { b.asImageBitmap() } }
    val (i, b) = last ?: return scaled
    val previous = i == index - 1 || (index == 0 && i == count - 1)
    return if (i == index || previous) b else scaled
}

@Composable
internal fun ZoomedImage(bitmap: ImageBitmap, zoom: ZoomState) {
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        // Show crisp pixels when zoomed in so compression artifacts are visible, not smoothed over.
        filterQuality = if (zoom.scale >= 2.5f) FilterQuality.None else FilterQuality.Medium,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom.scale
            scaleY = zoom.scale
            translationX = zoom.offset.x
            translationY = zoom.offset.y
        },
    )
}

// ---------------------------------------------------------------- Layouts

/** One pane: [content] stacked under a draggable divider; left of the line is original, right is compressed. */
@Composable
private fun SliderCompare(zoom: ZoomState, bars: Bars, content: @Composable BoxScope.(divider: Float) -> Unit) {
    var divider by rememberSaveable { mutableFloatStateOf(0.5f) }
    var width by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    val handleWidth = 48.dp
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { width = it.width.toFloat() }) {
        content(divider)
        Box(Modifier.matchParentSize().zoomInput(zoom, bars.toggle))
        Label("Original", Modifier.align(Alignment.TopStart).alpha(bars.fade))
        Label("Compressed", Modifier.align(Alignment.TopEnd).alpha(bars.fade))
        val handlePx = with(density) { handleWidth.toPx() }
        Box(
            Modifier
                .offset { IntOffset((width * divider - handlePx / 2).roundToInt(), 0) }
                .width(handleWidth)
                .fillMaxHeight()
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dx ->
                        change.consume()
                        divider = (divider + dx / width).coerceIn(0f, 1f)
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2
                drawLine(Color.White, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2.dp.toPx())
                drawCircle(Color.White, radius = 16.dp.toPx(), center = Offset(cx, size.height / 2))
                val r = 6.dp.toPx()
                val y = size.height / 2
                val arrow = Color(0xFF101418)
                drawLine(arrow, Offset(cx - 3, y), Offset(cx - 3 - r, y), 2.dp.toPx())
                drawLine(arrow, Offset(cx + 3, y), Offset(cx + 3 + r, y), 2.dp.toPx())
                drawLine(arrow, Offset(cx - 3 - r, y), Offset(cx - 3 - r / 2, y - r / 2), 2.dp.toPx())
                drawLine(arrow, Offset(cx - 3 - r, y), Offset(cx - 3 - r / 2, y + r / 2), 2.dp.toPx())
                drawLine(arrow, Offset(cx + 3 + r, y), Offset(cx + 3 + r / 2, y - r / 2), 2.dp.toPx())
                drawLine(arrow, Offset(cx + 3 + r, y), Offset(cx + 3 + r / 2, y + r / 2), 2.dp.toPx())
            }
        }
    }
}

/**
 * Two panes with synced zoom, packed together in the middle of the screen: tall pictures next to each other,
 * wide ones one above the other. "Original" sits above the pair and "Compressed" below it. One gesture layer
 * covers both panes, so a pinch can start with a finger on each. [aspect] is the picture's width/height.
 */
@Composable
private fun SideBySide(
    zoom: ZoomState, aspect: Float, bars: Bars, first: @Composable () -> Unit, second: @Composable () -> Unit,
    /** Which pane has the outline that says it is the one heard: true the second, null neither. */
    outlined: Boolean? = null,
    /** A long press on a pane, told whether it was the second. */
    onLongPress: ((Boolean) -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val a = if (aspect > 0f) aspect else 16f / 9f
        val sideways = a < 1f
        val gap = 2.dp
        val labelSpace = 40.dp
        val availH = maxHeight - labelSpace * 2
        // Each pane is exactly the picture's shape, as large as fits.
        val paneW: Dp
        val paneH: Dp
        if (sideways) {
            val w = minOf((maxWidth - gap) / 2, availH * a)
            paneW = w; paneH = w / a
        } else {
            val h = minOf((availH - gap) / 2, maxWidth / a)
            paneH = h; paneW = h * a
        }
        val density = LocalDensity.current
        val step = with(density) { (if (sideways) paneW + gap else paneH + gap).toPx() }
        val paneSizePx = with(density) { IntSize(paneW.roundToPx(), paneH.roundToPx()) }
        zoom.size = paneSizePx

        // Maps a point on the pair to the same point within one pane (both panes show the same spot).
        fun toPane(p: Offset): Offset = if (sideways) {
            Offset(if (p.x >= step) p.x - step else p.x, p.y)
        } else {
            Offset(p.x, if (p.y >= step) p.y - step else p.y)
        }

        // The gesture code below is only started again when the layout changes: it calls the latest function.
        val longPress by rememberUpdatedState(onLongPress)
        val outline = MaterialTheme.colorScheme.primary
        fun Modifier.pane(isSecond: Boolean) = size(paneW, paneH).clipToBounds()
            .drawWithContent {
                drawContent()
                if (outlined == isSecond) drawRect(outline, style = Stroke(3.dp.toPx()))
            }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val pairW = if (sideways) paneW * 2 + gap else paneW
            Box(Modifier.width(pairW).height(labelSpace), contentAlignment = Alignment.BottomStart) {
                Label("Original", Modifier.alpha(bars.fade))
            }
            Box {
                if (sideways) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        Box(Modifier.pane(false)) { first() }
                        Box(Modifier.pane(true)) { second() }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        Box(Modifier.pane(false)) { first() }
                        Box(Modifier.pane(true)) { second() }
                    }
                }
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(zoom, sideways, step) {
                            detectTransformGestures { c, pan, z, _ -> zoom.transform(toPane(c), pan, z) }
                        }
                        .pointerInput(zoom, sideways, step) {
                            detectTapKeepingState(
                                bars.toggle,
                                onLongPress = if (onLongPress == null) null else { p: Offset -> longPress?.invoke((if (sideways) p.x else p.y) >= step) },
                            ) { zoom.doubleTap(toPane(it)) }
                        },
                )
            }
            Box(Modifier.width(pairW).height(labelSpace), contentAlignment = if (sideways) Alignment.TopEnd else Alignment.TopStart) {
                Label("Compressed", Modifier.alpha(bars.fade))
            }
        }
    }
}

@Composable
private fun Label(text: String, modifier: Modifier) {
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        modifier = modifier
            .padding(8.dp)
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

// ---------------------------------------------------------------- Videos

@Composable
private fun VideoCompare(entry: MediaEntry, sideBySide: Boolean, zoom: ZoomState, bars: Bars) {
    val context = LocalContext.current
    // Both pictures play without sound, so they run on the same clock: a player with sound goes by the audio device's,
    // which starts late and wanders. The sound comes from players of its own, which follow them. If the sound was
    // converted, the compressed file's runs along with the original's and only one is turned up, so changing is immediate.
    fun player(source: Uri, without: Int) = ExoPlayer.Builder(context).build().apply {
        setMediaItem(MediaItem.fromUri(source))
        setSeekParameters(SeekParameters.EXACT)
        trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(without, true).build()
        prepare()
    }
    val original = remember(entry.id) { player(entry.originalSource(), without = C.TRACK_TYPE_AUDIO) }
    val compressed = remember(entry.id) { player(Uri.fromFile(File(entry.outputFile!!)), without = C.TRACK_TYPE_AUDIO) }
    val sound = remember(entry.id) { player(entry.originalSource(), without = C.TRACK_TYPE_VIDEO) }
    val otherSound = remember(entry.id) {
        if (!entry.audioConverted) null
        else player(Uri.fromFile(File(entry.outputFile!!)), without = C.TRACK_TYPE_VIDEO).apply { volume = 0f }
    }
    val sounds = listOfNotNull(sound, otherSound)
    fun loading() = sounds.any { it.playbackState == Player.STATE_BUFFERING }

    // Which side is heard, if they differ: in the slider view the one there is more of, side by side the one picked
    // with a long press. The original to begin with.
    var mostlyCompressed by remember { mutableStateOf(false) }
    var pickedCompressed by rememberSaveable { mutableStateOf(false) }
    val hearCompressed = otherSound != null && if (sideBySide) pickedCompressed else mostlyCompressed
    LaunchedEffect(hearCompressed) {
        sound.volume = if (hearCompressed) 0f else 1f
        otherSound?.volume = if (hearCompressed) 1f else 0f
    }
    val haptics = LocalHapticFeedback.current

    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var seeking by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }

    DisposableEffect(entry.id) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
        }
        original.addListener(listener)
        onDispose {
            original.removeListener(listener)
            original.release()
            compressed.release()
            sounds.forEach { it.release() }
        }
    }


    // Sound takes a moment to come out after it is started: the pictures wait for it, so that they go together.
    suspend fun start() {
        // Loaded first: after a jump it isn't at once, and its position would seem to move before it is heard.
        while (loading()) delay(5)
        sounds.forEach { it.play() }
        if (sound.currentTracks.containsType(C.TRACK_TYPE_AUDIO)) {
            val from = sound.currentPosition
            withTimeoutOrNull(1000) { while (sound.currentPosition <= from) delay(5) }
        }
        original.play(); compressed.play()
    }

    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf<Job?>(null) }
    fun setPlaying(p: Boolean) {
        playing = p
        starting?.cancel()
        if (!p) {
            original.pause(); compressed.pause(); sounds.forEach { it.pause() }
            // Both jump to the same spot: the picture a player stops on isn't always the one for the time it reports,
            // so moving only one could leave them a frame apart. Halfway between two frames, so both pick the same one.
            var at = original.currentPosition
            val rate = original.videoFormat?.frameRate ?: 0f
            if (rate > 0f) at = (((at * rate / 1000).toLong() + 0.5f) * 1000 / rate).toLong()
            original.seekTo(at); compressed.seekTo(at)
        } else {
            compressed.seekTo(original.currentPosition)
            sounds.forEach { it.seekTo(original.currentPosition) }
            starting = scope.launch { start() }
        }
    }

    // Keeps the compressed video in step with the original. The players don't loop by themselves, as their lengths
    // differ slightly and they would drift further apart each time round: both are started over together.
    LaunchedEffect(entry.id) {
        suspend fun ready() {
            while (original.playbackState != Player.STATE_READY || compressed.playbackState != Player.STATE_READY || loading()) delay(10)
        }
        var nudge = 1f
        while (true) {
            if (!seeking) position = original.currentPosition
            duration = original.duration.coerceAtLeast(0)
            var wanted = 1f
            if (playing && !seeking) {
                if (original.playbackState == Player.STATE_ENDED) {
                    // The sound comes out a little after the pictures: let it finish rather than cutting its end off.
                    withTimeoutOrNull(500) { while (sounds.any { it.isPlaying }) delay(10) }
                    original.pause(); compressed.pause(); sounds.forEach { it.pause() }
                    original.seekTo(0); compressed.seekTo(0); sounds.forEach { it.seekTo(0) }
                    ready()
                    if (playing) {
                        starting?.cancel()
                        starting = scope.launch { start() }
                        starting?.join()
                    }
                } else if (original.isPlaying && compressed.playbackState != Player.STATE_ENDED) {
                    // A small gap is closed by playing a little slower or faster, which doesn't stutter as a seek does.
                    val ahead = compressed.currentPosition - original.currentPosition
                    if (abs(ahead) > 200) compressed.seekTo(original.currentPosition)
                    else if (abs(ahead) > 10) wanted = if (ahead > 0) 0.93f else 1.07f
                    // The sound is left to play: each jump is heard, and it always starts a little behind, so correcting
                    // small gaps made it stutter. Only one that fell far behind (the phone was busy) is moved.
                    sounds.forEach { if (it.isPlaying && abs(it.currentPosition - original.currentPosition) > 1000) it.seekTo(original.currentPosition) }
                }
            }
            if (wanted != nudge || compressed.playbackParameters.speed != speed * wanted) {
                nudge = wanted
                compressed.playbackParameters = PlaybackParameters(speed * wanted)
            }
            delay(30)
        }
    }

    // Plays by itself, once all are ready so they start together.
    LaunchedEffect(entry.id) {
        while (original.playbackState != Player.STATE_READY || compressed.playbackState != Player.STATE_READY || loading()) delay(20)
        setPlaying(true)
    }

    // Leaving the app must not leave the video playing.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (playing) setPlaying(false) }

    zoom.contentAspect = aspect
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (sideBySide) {
                SideBySide(
                    zoom, aspect, bars,
                    first = { VideoSurface(original, aspect, zoom, clipLeft = null) },
                    second = { VideoSurface(compressed, aspect, zoom, clipLeft = null) },
                    outlined = if (otherSound == null) null else pickedCompressed,
                    onLongPress = if (otherSound == null) null else { second ->
                        pickedCompressed = second
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                )
            } else {
                SliderCompare(zoom, bars) { divider ->
                    // The compressed side is right of the line; in the middle, the original is heard.
                    SideEffect { mostlyCompressed = divider < 0.5f }
                    VideoSurface(original, aspect, zoom, clipLeft = null)
                    VideoSurface(compressed, aspect, zoom, clipLeft = divider)
                }
            }
        }
        Hideable(bars) { Row(
            Modifier.fillMaxWidth().background(Color.Black).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { setPlaying(!playing) }) {
                Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play")
            }
            Slider(
                value = if (duration > 0) position.toFloat() / duration else 0f,
                onValueChange = { f ->
                    seeking = true
                    position = (f * duration).toLong()
                    original.seekTo(position)
                    compressed.seekTo(position)
                    sounds.forEach { it.seekTo(position) }
                },
                onValueChangeFinished = { seeking = false },
                modifier = Modifier.weight(1f),
            )
            Text(clock(position), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 6.dp))
            TextButton(onClick = {
                speed = when (speed) { 1f -> 0.5f; 0.5f -> 0.25f; else -> 1f }
                val params = PlaybackParameters(speed)
                original.playbackParameters = params
                compressed.playbackParameters = params
                sounds.forEach { it.playbackParameters = params }
            }) { Text(if (speed == 1f) "1×" else "${speed}×") }
        } }
        Spacer(Modifier.height(2.dp))
    }
}

private class SurfaceParams(val aspect: Float, val scale: Float, val offset: Offset, val clipLeft: Float?)

/**
 * A TextureView zoomed via its own transform matrix (so it matches the image zoom exactly), and clipped to the
 * right of [clipLeft] (fraction of width) for slider mode.
 */
@Composable
private fun VideoSurface(player: ExoPlayer, aspect: Float, zoom: ZoomState, clipLeft: Float?) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                player.setVideoTextureView(tv)
                tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> applySurface(v as TextureView) }
            }
        },
        update = { tv ->
            tv.tag = SurfaceParams(aspect, zoom.scale, zoom.offset, clipLeft)
            applySurface(tv)
        },
        onRelease = { tv -> player.clearVideoTextureView(tv) },
    )
}

private fun applySurface(tv: TextureView) {
    val p = tv.tag as? SurfaceParams ?: return
    val vw = tv.width.toFloat()
    val vh = tv.height.toFloat()
    if (vw <= 0f || vh <= 0f) return
    // TextureView stretches the video to fill the view; first shrink it back to an aspect-correct fit.
    var fw = vw
    var fh = vw / p.aspect
    if (fh > vh) {
        fh = vh
        fw = vh * p.aspect
    }
    val m = Matrix()
    m.setScale(fw / vw, fh / vh, vw / 2, vh / 2)
    m.postScale(p.scale, p.scale, vw / 2, vh / 2)
    m.postTranslate(p.offset.x, p.offset.y)
    tv.setTransform(m)
    tv.clipBounds = p.clipLeft?.let { Rect((vw * it).roundToInt(), 0, vw.toInt(), vh.toInt()) }
    tv.invalidate()
}

/** The untouched original: our cached copy once the gallery file has been replaced. */
private fun MediaEntry.originalSource(): Uri = originalCopy?.let { Uri.fromFile(File(it)) } ?: uri
