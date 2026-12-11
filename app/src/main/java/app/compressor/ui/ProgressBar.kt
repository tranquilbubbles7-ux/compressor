package app.compressor.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A progress bar without the dot Material draws at its far end. */
@Composable
fun ProgressBar(
    progress: () -> Float, modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.linearColor, trackColor: Color = ProgressIndicatorDefaults.linearTrackColor,
) {
    LinearProgressIndicator(progress = progress, modifier = modifier, color = color, trackColor = trackColor, drawStopIndicator = {})
}

/** For the search for duplicates: green, muted once it is full, with the percentage next to it. */
@Composable
fun SearchProgressBar(progress: () -> Float, modifier: Modifier = Modifier) {
    val color by animateColorAsState(if (progress() < 1f) SearchGreen else SearchGreenDone, tween(500), label = "search progress")
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        ProgressBar(progress, Modifier.weight(1f).height(3.dp), color, SearchGreenTrack)
        // As wide as "100%", so the bar's length stays the same.
        Text(
            "${(progress() * 100).toInt()}%", textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.padding(start = 8.dp).widthIn(min = 36.dp),
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
