package app.compressor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val WarnAmber = Color(0xFFFFC46B)
val ErrorRed = Color(0xFFFF8A80)
val OriginalGold = Color(0xFFFFD54F)

/** The search for duplicates: not the accent blue, which the line under the open tab has. */
val SearchGreen = Color(0xFF5FE3A1)
val SearchGreenDone = Color(0xFF3B7358)
val SearchGreenTrack = Color(0xFF173A2A)

/** Color for "Saved X MB" figures: follows the theme accent. */
val SavedColor: Color
    @Composable get() = MaterialTheme.colorScheme.tertiary

/** Bright sky blue on near-black. */
private val AppColors = darkColorScheme(
    primary = Color(0xFF5CCBFF),
    onPrimary = Color(0xFF00344B),
    primaryContainer = Color(0xFF00658F),
    onPrimaryContainer = Color(0xFFC6EBFF),
    secondary = Color(0xFFB4CAD6),
    secondaryContainer = Color(0xFF1F3643),
    onSecondaryContainer = Color(0xFFCCE8F5),
    tertiary = Color(0xFF5CCBFF),
    // Near-black backgrounds; cards and bars step up just enough to stay distinct.
    background = Color(0xFF050607),
    surface = Color(0xFF050607),
    surfaceVariant = Color(0xFF15191C),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0C0D),
    surfaceContainer = Color(0xFF0F1214),
    surfaceContainerHigh = Color(0xFF171B1E),
    surfaceContainerHighest = Color(0xFF1F2427),
    onSurface = Color(0xFFE0E3E5),
    onSurfaceVariant = Color(0xFFA5B0B7),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, content = content)
}
