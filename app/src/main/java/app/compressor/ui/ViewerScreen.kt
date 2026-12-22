@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.compressor.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.compressor.FullFrames
import app.compressor.GifFrames
import app.compressor.ImageCompressor
import app.compressor.LibraryItem
import app.compressor.formatSize
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Full-screen viewer for the picker and the duplicates screen: swipe between the album's items, pinch or double-tap to zoom photos,
 * play videos, and select/unselect the current item. Tap to hide or show the controls,
 * or the top bar for the file's full path.
 */
@Composable
fun ViewerScreen(
    items: List<LibraryItem>,
    startIndex: Int,
    selected: MutableList<Uri>,
    onClose: () -> Unit,
    /** Also show the folder each file is in. */
    showPath: Boolean = false,
    canSelect: (LibraryItem) -> Boolean = { true },
    onToggle: (LibraryItem) -> Unit = { if (it.uri in selected) selected.remove(it.uri) else selected.add(it.uri) },
) {
    BackHandler(onBack = onClose)
    val pager = rememberPagerState(initialPage = startIndex) { items.size }
    var chrome by remember { mutableStateOf(true) }
    /** Whether the top bar shows the whole name and path. */
    var details by remember { mutableStateOf(false) }
    // One zoom per page; the pager only swipes while the current photo is not zoomed in.
    val zooms = remember { HashMap<Int, ZoomState>() }
    fun zoomFor(page: Int) = zooms.getOrPut(page) { ZoomState() }
    val currentZoomed = zoomFor(pager.currentPage).scale > 1.01f

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !currentZoomed,
            beyondViewportPageCount = 1,
            key = { items[it].uri.toString() },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            if (item.isGif) {
                GifPage(item.uri, active = pager.settledPage == page, zoom = zoomFor(page), controls = chrome, onControls = { chrome = it })
            } else if (item.durationMs > 0) {
                VideoPage(item.uri, active = pager.settledPage == page, controls = chrome, onControls = { chrome = it })
            } else {
                PhotoPage(item.uri, zoomFor(page), onTap = { chrome = !chrome })
            }
        }

        val item = items[pager.currentPage]
        val resolution = resolutionOf(item)
        val isSelected = item.uri in selected
        AnimatedVisibility(visible = chrome, enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = if (details) 0.75f else 0.55f))
                    .clickable(interactionSource = null, indication = null, onClickLabel = "Full path") { details = !details }
                    .statusBarsPadding()
                    .animateContentSize(tween(150))
                    .heightIn(min = if (showPath) 72.dp else 56.dp)
                    .padding(end = 8.dp, bottom = if (details) 8.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(item.name, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = if (details) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${resolution?.let { "$it | " }.orEmpty()}${formatSize(item.size)} · ${pager.currentPage + 1} of ${items.size}",
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (showPath || details) Text(
                        if (details) item.path else folderPath(item), color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall,
                        maxLines = if (details) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                // Select / unselect this item.
                if (canSelect(item)) Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .pointerInput(item.uri, isSelected) {
                            detectTapGestures { onToggle(item) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    // Not animated when moving on to another file.
                    key(item.uri) { SelectionMark(isSelected, Modifier.size(26.dp).semantics { if (isSelected) contentDescription = "Selected" }) }
                }
            }
        }
    }
}

/** The size in pixels of [item] as it is shown, for photos, videos and GIFs; null while unknown. */
@Composable
private fun resolutionOf(item: LibraryItem): String? {
    val context = LocalContext.current
    var size by remember(item.uri) { mutableStateOf(pixels(item)) }
    LaunchedEffect(item.uri) {
        if (size == null) size = withContext(Dispatchers.IO) { readResolution(context, item) }
    }
    return size
}

private fun readResolution(context: Context, item: LibraryItem): String? {
    fun text(w: Int, h: Int, turned: Boolean) = if (w <= 0 || h <= 0) null else if (turned) "$h×$w" else "$w×$h"
    // Android's list of files knows it already.
    runCatching {
        val cols = arrayOf(MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.ORIENTATION)
        context.contentResolver.query(item.uri, cols, null, null, null)?.use { c ->
            if (c.moveToFirst()) text(c.getInt(0), c.getInt(1), c.getInt(2) % 180 != 0) else null
        }
    }.getOrNull()?.let { return it }
    // Not listed there (or not for this file): read it from the file.
    return runCatching {
        if (item.durationMs > 0) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, item.uri)
                fun number(key: Int) = r.extractMetadata(key)?.toIntOrNull() ?: 0
                text(
                    number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                    number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0,
                )
            } finally {
                r.release()
            }
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            val turned = context.contentResolver.openInputStream(item.uri)?.use { ExifInterface(it).rotationDegrees % 180 != 0 } == true
            text(options.outWidth, options.outHeight, turned)
        }
    }.getOrNull()
}

@Composable
private fun PhotoPage(uri: Uri, zoom: ZoomState, onTap: () -> Unit) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try {
            // Large enough to zoom into real detail while keeping a few neighbouring pages in memory.
            val b = withContext(Dispatchers.IO) { ImageCompressor.decodeOriented(context, uri, 3072) }
            zoom.contentAspect = b.width.toFloat() / b.height
            bitmap = b.asImageBitmap()
        } catch (_: Throwable) {
            failed = true
        }
    }
    Box(
        Modifier.fillMaxSize().viewerZoom(zoom, onTap = onTap),
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        when {
            failed -> Text("Couldn't open this file", color = Color.White)
            b == null -> CircularProgressIndicator()
            else -> ZoomedImage(b, zoom)
        }
    }
}

/**
 * Pinch zooms; one-finger drags pan only while zoomed, so the pager can swipe otherwise.
 *
 * With [doubleTapZoom], a second tap zooms instead, and [onTap] doesn't run at all, so what it toggles stays as it was.
 * It therefore waits briefly for that second tap; without [doubleTapZoom] it runs at once.
 */
@Composable
private fun Modifier.viewerZoom(zoom: ZoomState, doubleTapZoom: Boolean = true, onTap: () -> Unit): Modifier {
    // The gesture code below starts once per page and would keep the first [onTap] it was given, with the values it
    // saw then (such as whether the controls were showing): it always calls the latest one instead.
    val tap by rememberUpdatedState(onTap)
    return this
        .onSizeChanged { zoom.size = it }
        .pointerInput(zoom) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.count { it.pressed }
                    if (fingers >= 2 || zoom.scale > 1.01f) {
                        val z = event.calculateZoom()
                        val pan = event.calculatePan()
                        if (z != 1f || pan != Offset.Zero) {
                            zoom.transform(event.calculateCentroid(), pan, z)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
        .pointerInput(zoom) {
            if (!doubleTapZoom) {
                detectTapGestures(onTap = { tap() })
                return@pointerInput
            }
            detectTapKeepingState(onTap = { tap() }, onDoubleTap = { zoom.doubleTap(it) })
        }
}

/**
 * A GIF that plays like a video: play/pause, step one frame back or forward, and scrub through it on the seek
 * bar. Pinch to zoom. Frames are only decoded while it is the page on screen.
 */
@Composable
private fun GifPage(uri: Uri, active: Boolean, zoom: ZoomState, controls: Boolean, onControls: (Boolean) -> Unit) {
    val context = LocalContext.current
    var gif by remember(uri) { mutableStateOf<GifFrames?>(null) }
    var full by remember(uri) { mutableStateOf<FullFrames?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    if (!active) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    LaunchedEffect(uri) {
        try {
            val g = withContext(Dispatchers.IO) { GifFrames.load(context, uri) }
            zoom.contentAspect = g.width.toFloat() / g.height
            gif = g
            full = withContext(Dispatchers.IO) { runCatching { FullFrames.gif(context, uri) }.getOrNull() }
        } catch (_: Throwable) {
            failed = true
        }
    }
    DisposableEffect(uri) { onDispose { gif?.frames?.forEach { it.recycle() }; gif = null; full?.close(); full = null } }
    val g = gif
    if (g == null || g.frames.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (failed) Text("Couldn't open this file", color = Color.White) else CircularProgressIndicator()
        }
        return
    }
    val images = remember(g) { g.frames.map { it.asImageBitmap() } }
    var index by remember(g) { mutableIntStateOf(0) }
    var playing by remember(g) { mutableStateOf(true) }
    var scrub by remember(g) { mutableStateOf<Float?>(null) }
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(g, playing, scrub) {
        while (playing && scrub == null && images.size > 1) {
            delay(g.delaysMs[index].toLong())
            index = (index + 1) % images.size
        }
    }
    LaunchedEffect(controls, playing, touched) {
        if (controls && playing) {
            delay(3000)
            onControls(false)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().viewerZoom(zoom, doubleTapZoom = false) { onControls(!controls); touched++ }, contentAlignment = Alignment.Center) {
            ZoomedImage(fullOr(full, index, images.size, images[index]), zoom)
        }
        PlaybackOverlay(
            visible = controls,
            playing = playing,
            positionMs = scrub?.let { (it * g.durationMs).toLong() } ?: g.startOf(index),
            durationMs = g.durationMs,
            backIcon = Icons.Filled.SkipPrevious, backLabel = "Previous frame",
            forwardIcon = Icons.Filled.SkipNext, forwardLabel = "Next frame",
            onBack = { playing = false; index = (index - 1 + images.size) % images.size; touched++ },
            onForward = { playing = false; index = (index + 1) % images.size; touched++ },
            onPlayPause = { playing = !playing; touched++ },
            onScrub = { f -> scrub = f; index = g.frameAt((f * g.durationMs).toLong()); touched++ },
            onScrubEnd = { scrub = null },
            showMillis = g.durationMs < 60_000,
        )
    }
}

/**
 * A video with simple controls: skip back, play/pause and skip forward in the middle, the time and seek bar
 * above the navigation bar. Tap to show or hide them; they hide by themselves after a few seconds of playback.
 * It only loads and plays while it is the page on screen.
 */
@Composable
private fun VideoPage(uri: Uri, active: Boolean, controls: Boolean, onControls: (Boolean) -> Unit) {
    val context = LocalContext.current
    if (!active) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    // Leaving the app must not leave the video playing.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }

    var playing by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var seekTo by remember { mutableStateOf<Float?>(null) }
    var touched by remember { mutableIntStateOf(0) } // bumps on every interaction to restart the auto-hide timer
    LaunchedEffect(player) {
        while (true) {
            if (seekTo == null) position = player.currentPosition
            duration = player.duration.coerceAtLeast(0)
            playing = player.playWhenReady
            delay(200)
        }
    }
    LaunchedEffect(controls, playing, touched) {
        if (controls && playing) {
            delay(3000)
            onControls(false)
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
        )
        // Taps anywhere toggle the controls (and the top bar).
        Box(Modifier.fillMaxSize().pointerInput(controls) { detectTapGestures { onControls(!controls); touched++ } })

        PlaybackOverlay(
            visible = controls,
            playing = playing,
            positionMs = seekTo?.let { (it * duration).toLong() } ?: position,
            durationMs = duration,
            backIcon = Icons.Filled.Replay5, backLabel = "Back 5 seconds",
            forwardIcon = Icons.Filled.Forward10, forwardLabel = "Forward 10 seconds",
            onBack = { player.seekTo((player.currentPosition - 5_000).coerceAtLeast(0)); touched++ },
            onForward = { player.seekTo((player.currentPosition + 10_000).coerceAtMost(player.duration.coerceAtLeast(0))); touched++ },
            onPlayPause = {
                if (player.playWhenReady) player.pause() else player.play()
                playing = player.playWhenReady; touched++
            },
            onScrub = { seekTo = it; touched++ },
            onScrubEnd = {
                seekTo?.let { player.seekTo((it * duration).toLong()) }
                seekTo = null
            },
        )
    }
}

/**
 * Player controls shared by videos and GIFs: back / play-pause / forward in the middle, and the time right above
 * a slim seek bar, kept clear of the navigation bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackOverlay(
    visible: Boolean,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    backIcon: ImageVector, backLabel: String,
    forwardIcon: ImageVector, forwardLabel: String,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onPlayPause: () -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    showMillis: Boolean = false,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundButton(backIcon, backLabel, 48.dp, onBack)
                RoundButton(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", 64.dp, onPlayPause)
                RoundButton(forwardIcon, forwardLabel, 48.dp, onForward)
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                    Text(clock(positionMs, showMillis), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.weight(1f))
                    Text(clock(durationMs, showMillis), color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelMedium)
                }
                ScrubBar(
                    fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    onScrub = onScrub,
                    onScrubEnd = onScrubEnd,
                )
            }
        }
    }
}

/** A slim white seek bar with a small round thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScrubBar(fraction: Float, onScrub: (Float) -> Unit, onScrubEnd: () -> Unit, modifier: Modifier = Modifier) {
    val colors = SliderDefaults.colors(
        thumbColor = Color.White,
        activeTrackColor = Color.White,
        inactiveTrackColor = Color.White.copy(alpha = 0.3f),
    )
    Slider(
        value = fraction,
        onValueChange = onScrub,
        onValueChangeFinished = onScrubEnd,
        colors = colors,
        thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(Color.White)) },
        track = { state ->
            SliderDefaults.Track(
                sliderState = state,
                colors = colors,
                drawStopIndicator = null,
                thumbTrackGapSize = 0.dp,
                modifier = Modifier.height(4.dp),
            )
        },
        modifier = modifier.fillMaxWidth().height(28.dp),
    )
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, size: Dp, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(size * 0.55f))
    }
}

/** m:ss (h:mm:ss for long videos); with [millis], m:ss.t so short GIFs show progress. */
internal fun clock(ms: Long, millis: Boolean = false): String {
    val s = ms / 1000
    return when {
        s >= 3600 -> String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        millis -> String.format(Locale.US, "%d:%02d.%d", s / 60, s % 60, (ms % 1000) / 100)
        else -> String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
