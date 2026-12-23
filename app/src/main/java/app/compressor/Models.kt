package app.compressor

import android.net.Uri
import java.io.File
import java.util.Locale

enum class MediaKind { IMAGE, VIDEO, GIF }

enum class ItemStatus { PENDING, RUNNING, DONE, NO_GAIN, FAILED }

data class MediaEntry(
    val id: Long,
    val uri: Uri,
    val name: String,
    val mime: String,
    val kind: MediaKind,
    val originalSize: Long,
    val status: ItemStatus = ItemStatus.PENDING,
    val progress: Float = 0f,
    /** Compressed file in the app cache, used for the before/after comparison. */
    val outputFile: String? = null,
    /** Copy saved to the gallery (Pictures/Compressor or Movies/Compressor). */
    val savedUri: Uri? = null,
    val compressedSize: Long = 0,
    /** Bytes this item added to the all-time total (so a re-compress can undo it). */
    val countedSavings: Long = 0,
    val originalWidth: Int = 0,
    val originalHeight: Int = 0,
    /** Full path of the original file, once known. */
    val originalPath: String? = null,
    /** The sound wasn't AAC, so it was converted and may sound different. Otherwise it is copied as it is. */
    val audioConverted: Boolean = false,
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
    val error: String? = null,
    /** True when the compressed file was written over the original. */
    val replaced: Boolean = false,
    /** Copy of the original's bytes (cache) kept after replacing it, for comparing and re-compressing. */
    val originalCopy: String? = null,
    /** "Decide after" mode: compressed and waiting for Replace or Delete. */
    val awaitingChoice: Boolean = false,
) {
    /** A compressed version exists that the user can still throw away (not when it already replaced the original). */
    val canDelete: Boolean get() = awaitingChoice || (savedUri != null && !replaced)

    /** A video such as WebM that can't be written over: replacing it puts an MP4 in its place. */
    val becomesMp4: Boolean get() = kind == MediaKind.VIDEO && mime !in setOf("video/mp4", "video/quicktime", "video/3gpp")

    /** What the original is, as shown when a file changes type. */
    val typeName: String get() = typeName(mime.substringAfter('/'))

    /** The type the compressed file has, if it isn't the original's. MOV and 3GP videos keep their names. */
    val newType: String? get() {
        val made = typeName(outputFile?.substringAfterLast('.') ?: return null)
        return made.takeIf { if (kind == MediaKind.VIDEO) becomesMp4 else made != typeName }
    }

    val savedBytes: Long get() = originalSize - compressedSize
    val savedPercent: Double
        get() = if (originalSize > 0) savedBytes * 100.0 / originalSize else 0.0
    val hasResult: Boolean get() = outputFile != null && (status == ItemStatus.DONE || status == ItemStatus.NO_GAIN)
}

/** "PNG", "WebP"... for a file extension or the end of a MIME type. */
fun typeName(type: String): String = when (val t = type.lowercase()) {
    "jpg", "jpeg" -> "JPEG"
    "webp" -> "WebP"
    "webm" -> "WebM"
    "quicktime" -> "MOV"
    "3gpp" -> "3GP"
    "x-matroska" -> "MKV"
    else -> t.uppercase()
}

enum class SaveMode(val label: String, val chip: String) {
    /** Compress first, then choose per file (or for all) whether to replace the original or throw the result away. */
    ASK("Decide after", "Decide after"),
    REPLACE("Replace original", "Replace"),
    COPY("Keep original", "Keep original"),
}

enum class ImageFormat(val label: String) {
    AUTO("Auto"), SAME("Same"), JPEG("JPEG"), WEBP("WebP")
}

data class ImageSettings(
    val quality: Int = 75,
    /** Longest side in pixels, 0 = keep original resolution. */
    val maxDimension: Int = 0,
    val format: ImageFormat = ImageFormat.AUTO,
)

enum class VideoResolution(val label: String, val shortSide: Int) {
    ORIGINAL("Original", 0), P1080("1080p", 1080), P720("720p", 720), P480("480p", 480)
}

/** Bits per pixel per frame used to derive the target bitrate. */
enum class VideoQuality(val label: String, val bitsPerPixel: Double) {
    HIGH("High", 0.10), MEDIUM("Medium", 0.07), LOW("Low", 0.045)
}

enum class VideoCodec(val label: String) { H264("H.264"), HEVC("H.265") }

/** A compressed file in the app cache, with its size in pixels and the original's (as displayed). */
data class CompressResult(val file: File, val mime: String, val width: Int, val height: Int, val originalWidth: Int, val originalHeight: Int, val audioConverted: Boolean = false)

/** What GIFs become: a smaller GIF, an animated WebP (still loops), or an MP4 (smallest, plays as a video). */
enum class GifOutput(val label: String) { GIF("GIF"), WEBP("WebP"), MP4("MP4") }

/** GIF re-encoding: [maxWidth] 0 = keep size; [colors] up to 256 (GIF only); [maxFps] 0 = keep every frame. */
data class GifSettings(
    val maxWidth: Int = 0,
    val colors: Int = 128,
    val maxFps: Int = 15,
    val output: GifOutput = GifOutput.GIF,
)

data class VideoSettings(
    val resolution: VideoResolution = VideoResolution.P1080,
    val quality: VideoQuality = VideoQuality.MEDIUM,
    val codec: VideoCodec = VideoCodec.HEVC,
)

/** "12.34 MB", or "1.23 GB" from 1000 MB up (including sizes that would round to 1000.00 MB). */
fun formatSize(bytes: Long): String =
    if (bytes >= 999_995_000) String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    else String.format(Locale.US, "%.2f MB", bytes / 1_000_000.0)

fun formatPercent(p: Double): String = String.format(Locale.US, "%.1f%%", p)
