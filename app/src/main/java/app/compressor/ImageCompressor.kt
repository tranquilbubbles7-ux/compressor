package app.compressor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ImageCompressor {

    /** EXIF tags copied to the compressed photo so galleries keep date, camera and location. */
    private val KEPT_TAGS = listOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
    )

    private val DATE_TAGS = setOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
    )

    /**
     * [keepDates]: copy the original's capture date into the new file (it then sorts where the original does in
     * the gallery). Off for a separate copy, which should be a normal new file dated now.
     */
    fun compress(context: Context, entry: MediaEntry, source: Uri, settings: ImageSettings, outDir: File, keepDates: Boolean = true): CompressResult {
        // Only its first frame could be kept, which would pass for a huge saving.
        require(!isAnimatedWebp(context, source)) { "Animated WebP isn't supported" }
        val bounds = rawBounds(context, source)
        val orientation = readExif(context, source)
        val rotated = orientation?.rotationDegrees?.let { it == 90 || it == 270 } ?: false
        val origW = if (rotated) bounds.second else bounds.first
        val origH = if (rotated) bounds.first else bounds.second

        val (format, mime, ext) = chooseFormat(entry.mime, settings.format)
        val outFile = File(outDir, "${entry.id}_compressed.$ext")
        val hasExif = ext == "jpg" || ext == "webp"

        fun encode(bitmap: Bitmap, orientationTag: Int): CompressResult {
            val toEncode = if (format == Bitmap.CompressFormat.JPEG && bitmap.hasAlpha()) flattenOnWhite(bitmap) else bitmap
            outFile.outputStream().buffered().use { out ->
                check(toEncode.compress(format, settings.quality, out)) { "Image encoder failed" }
            }
            if (hasExif) copyExif(context, source, outFile, keepDates, orientationTag)
            val swap = orientationTag in SIDEWAYS
            val result = CompressResult(
                outFile, mime,
                if (swap) toEncode.height else toEncode.width, if (swap) toEncode.width else toEncode.height,
                origW, origH,
            )
            if (toEncode !== bitmap) toEncode.recycle()
            bitmap.recycle()
            return result
        }

        // Cameras store vertical photos sideways plus a "rotate me" tag. Keep exactly that: a gallery may go on using
        // its old (sideways) thumbnail after a replace, and it only turns it upright if the tag is still there.
        val tag = orientation?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) ?: 0
        if (hasExif && mime == entry.mime && tag in 2..8) {
            val result = encode(decodeScaled(context, source, settings.maxDimension), tag)
            val written = runCatching { ExifInterface(outFile.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)
            if (written == tag) return result
            // The tag could not be written: turn the pixels upright instead.
        }
        return encode(decodeOriented(context, source, settings.maxDimension), ExifInterface.ORIENTATION_NORMAL)
    }

    private val SIDEWAYS = setOf(
        ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270,
    )

    /** Decodes with EXIF rotation applied, scaling so the longest side is at most [maxDimension] (0 = no limit). */
    fun decodeOriented(context: Context, uri: Uri, maxDimension: Int): Bitmap =
        upright(decodeScaled(context, uri, maxDimension), readExif(context, uri))

    /** A small version of a picture, and the picture's full size as displayed. */
    class Small(val bitmap: Bitmap, val size: Size, val isPreview: Boolean)

    /**
     * A small version for comparing pictures, in standard colors: halved as often as the shorter side stays at least
     * [minSide]. With [preview], it is the one cameras store in the file if there is one, which is much quicker to read
     * but less exact.
     */
    // Opened without the GPS data: the picture doesn't need it, and Android counts reading it as using the location.
    fun decodeSmall(context: Context, uri: Uri, minSide: Int, preview: Boolean = false): Small =
        (context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Couldn't read the picture")).use { file ->
        val fd = file.fileDescriptor
        fun rewind() = Os.lseek(fd, 0, OsConstants.SEEK_SET)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(fd, null, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        require(w > 0 && h > 0) { "Not a readable image" }
        rewind()
        val exif = try { ExifInterface(fd) } catch (_: Exception) { null }
        val sideways = exif != null && exif.rotationDegrees % 180 != 0
        val size = if (sideways) Size(h, w) else Size(w, h)
        if (preview) exif?.let(::storedPreview)?.let {
            // Some have black bars, or are from before the photo was cropped.
            if (min(it.width, it.height) >= MIN_PREVIEW && abs(it.width.toFloat() / it.height * h / w - 1) < 0.015f) return Small(upright(it, exif), size, true)
            it.recycle()
        }
        opts.apply {
            inJustDecodeBounds = false
            inSampleSize = 1
            while (min(w, h) / (inSampleSize * 2) >= minSide) inSampleSize *= 2
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        rewind()
        val bmp = BitmapFactory.decodeFileDescriptor(fd, null, opts) ?: error("Could not decode image")
        Small(upright(bmp, exif), size, false)
    }

    private const val MIN_PREVIEW = 80

    private fun storedPreview(exif: ExifInterface): Bitmap? = try {
        exif.thumbnailBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    } catch (_: Exception) {
        null
    }

    private fun upright(bmp: Bitmap, exif: ExifInterface?): Bitmap {
        if (exif == null || (exif.rotationDegrees == 0 && !exif.isFlipped)) return bmp
        val m = Matrix()
        if (exif.isFlipped) m.postScale(-1f, 1f)
        m.postRotate(exif.rotationDegrees.toFloat())
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }

    /** Decodes the pixels as stored (no rotation), scaled like [decodeOriented]. */
    private fun decodeScaled(context: Context, uri: Uri, maxDimension: Int): Bitmap {
        val (rawW, rawH) = rawBounds(context, uri)
        require(rawW > 0 && rawH > 0) { "Not a readable image" }
        val longest = max(rawW, rawH)
        val scale = if (maxDimension in 1 until longest) maxDimension.toFloat() / longest else 1f
        val targetW = (rawW * scale).roundToInt().coerceAtLeast(1)
        val targetH = (rawH * scale).roundToInt().coerceAtLeast(1)

        var sample = 1
        while (rawW / (sample * 2) >= targetW && rawH / (sample * 2) >= targetH) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error("Could not decode image")

        if (bmp.width != targetW || bmp.height != targetH) {
            val scaled = Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        return bmp
    }

    private fun rawBounds(context: Context, uri: Uri): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
        return opts.outWidth to opts.outHeight
    }

    /** Reads the animation flag in the file's header ("RIFF" size "WEBP" "VP8X" size flags). */
    private fun isAnimatedWebp(context: Context, uri: Uri): Boolean = try {
        val h = ByteArray(21)
        context.contentResolver.openInputStream(uri)!!.use { DataInputStream(it).readFully(h) }
        String(h, 0, 4, Charsets.US_ASCII) == "RIFF" && String(h, 8, 8, Charsets.US_ASCII) == "WEBPVP8X" && (h[20].toInt() and 0x02) != 0
    } catch (_: IOException) {
        false
    }

    private fun readExif(context: Context, uri: Uri): ExifInterface? = try {
        context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
    } catch (_: Exception) {
        null
    }

    private fun chooseFormat(inputMime: String, pref: ImageFormat): Triple<Bitmap.CompressFormat, String, String> {
        val webp = Triple(webpFormat(), "image/webp", "webp")
        val jpeg = Triple(Bitmap.CompressFormat.JPEG, "image/jpeg", "jpg")
        val png = Triple(Bitmap.CompressFormat.PNG, "image/png", "png")
        return when (pref) {
            ImageFormat.JPEG -> jpeg
            ImageFormat.WEBP -> webp
            ImageFormat.SAME -> when (inputMime) {
                "image/png" -> png
                "image/webp" -> webp
                else -> jpeg
            }
            // PNG -> lossy WebP keeps transparency and is far smaller than re-encoding PNG.
            ImageFormat.AUTO -> when (inputMime) {
                "image/png", "image/webp" -> webp
                else -> jpeg
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    private fun flattenOnWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(src, 0f, 0f, null)
        }
        return out
    }

    private fun copyExif(context: Context, source: Uri, target: File, keepDates: Boolean, orientation: Int) {
        try {
            val src = readExif(context, source) ?: return
            val dst = ExifInterface(target.absolutePath)
            var any = false
            for (tag in KEPT_TAGS) {
                if (!keepDates && tag in DATE_TAGS) continue
                src.getAttribute(tag)?.let { dst.setAttribute(tag, it); any = true }
            }
            if (!any && orientation == ExifInterface.ORIENTATION_NORMAL) return
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            dst.saveAttributes()
        } catch (_: Exception) {
            // Metadata is best-effort; the compressed image is still valid.
        }
    }

    fun baseName(name: String): String = name.substringBeforeLast('.').ifBlank { "file" }
}
