@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.compressor

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.container.Mp4LocationData
import androidx.media3.container.Mp4TimestampData
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMuxer
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt

object VideoCompressor {

    data class Info(
        val width: Int,
        val height: Int,
        val bitrate: Int,
        val frameRate: Float,
        /** Recording time from the file's own header, if it has one. */
        val dateMs: Long? = null,
        val location: Pair<Float, Float>? = null,
        val durationMs: Long = 0,
    )

    /** Width/height as displayed (rotation applied), overall bitrate, and frame rate. */
    fun probe(context: Context, uri: Uri): Info {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val swap = rot == 90 || rot == 270
            return Info(
                if (swap) h else w, if (swap) w else h, br, frameRate(context, uri),
                dateMs = parseDate(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)),
                location = parseLocation(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)),
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
            )
        } finally {
            mmr.release()
        }
    }

    /** "20261209T212636.000Z" -> epoch ms. Files without a recording time report 1904/1970 dates. */
    private fun parseDate(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        for (pattern in listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss'Z'", "yyyyMMdd'T'HHmmss")) {
            try {
                val f = java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                val ms = f.parse(s)?.time ?: continue
                return ms.takeIf { it > 86_400_000L * 365 * 2 } // ignore "zero" dates
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** ISO-6709 "+37.4220-122.0841/" -> (lat, lon). */
    private fun parseLocation(s: String?): Pair<Float, Float>? {
        val m = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(s ?: return null) ?: return null
        return m.groupValues[1].toFloat() to m.groupValues[2].toFloat()
    }

    private fun frameRate(context: Context, uri: Uri): Float {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.takeIf { it.containsKey(MediaFormat.KEY_FRAME_RATE) }
                ?.let { f ->
                    try { f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() } catch (_: ClassCastException) { f.getFloat(MediaFormat.KEY_FRAME_RATE) }
                }
                ?.takeIf { it in 1f..240f } ?: 30f
        } catch (_: Exception) {
            30f
        } finally {
            ex.release()
        }
    }

    /** The format of the first sound track, or null if there is none. */
    private fun audioType(context: Context, uri: Uri): String? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            (0 until ex.trackCount).firstNotNullOfOrNull { i -> ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.takeIf { it.startsWith("audio/") } }
        } catch (_: Exception) {
            null
        } finally {
            ex.release()
        }
    }

    suspend fun compress(
        context: Context,
        entry: MediaEntry,
        settings: VideoSettings,
        outDir: File,
        source: Uri,
        /** Used as the recording time when the file itself has none (e.g. the gallery's date taken). */
        fallbackDateMs: Long?,
        /** False for a separate copy: it gets today's date, like any new video. */
        keepDates: Boolean = true,
        onProgress: (Float) -> Unit,
    ): CompressResult {
        val info = withContext(Dispatchers.IO) { probe(context, source) }
        require(info.width > 0 && info.height > 0) { "No video track found" }

        // Target size: scale the short side down to the chosen resolution, never up.
        val shortSide = min(info.width, info.height)
        val target = settings.resolution.shortSide
        val (outW, outH) = if (target in 1 until shortSide) {
            val s = target.toDouble() / shortSide
            even(info.width * s) to even(info.height * s)
        } else {
            even(info.width.toDouble()) to even(info.height.toDouble())
        }

        // Bitrate from bits-per-pixel, but always below the source's own video bitrate.
        var bitrate = (outW.toDouble() * outH * info.frameRate * settings.quality.bitsPerPixel).roundToInt()
        if (info.bitrate > 0) {
            val sourceVideoBitrate = (info.bitrate - 128_000).coerceAtLeast(info.bitrate / 2)
            bitrate = min(bitrate, (sourceVideoBitrate * 0.85).roundToInt())
        }
        bitrate = bitrate.coerceAtLeast(250_000)

        // Use H.265 only if an encoder handles this exact size; otherwise the encoder fallback would silently
        // shrink the video (e.g. software HEVC encoders limited to 512px). H.264 is the safe alternative.
        val hevcOk = EncoderUtil.getSupportedEncoders(MimeTypes.VIDEO_H265).any {
            EncoderUtil.isSizeSupported(it, MimeTypes.VIDEO_H265, outW, outH) ||
                EncoderUtil.isSizeSupported(it, MimeTypes.VIDEO_H265, outH, outW)
        }
        val mime = if (settings.codec == VideoCodec.HEVC && hevcOk) {
            MimeTypes.VIDEO_H265
        } else {
            MimeTypes.VIDEO_H264
        }

        val videoEffects = buildList {
            // Media3 skips re-encoding when it sees no real edit. This identity transform forces a re-encode so
            // the lower bitrate is actually applied even when the resolution stays the same.
            add(MatrixTransformation { android.graphics.Matrix() })
            if (outW != info.width || outH != info.height) {
                add(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT))
            }
        }
        // P3 videos are compressed from a relabeled copy, or their colours come out shifted (see labelAsBt709).
        val relabeled = File(outDir, "${entry.id}_source.mp4")
        val outFile = File(outDir, "${entry.id}_compressed.mp4")
        try {
            val input = withContext(Dispatchers.IO) {
                runCatching {
                    val p3 = context.contentResolver.openFileDescriptor(source, "r")?.use { fd ->
                        FileInputStream(fd.fileDescriptor).use { hasP3Colors(it.channel) }
                    } == true
                    if (!p3) return@runCatching source
                    context.contentResolver.openInputStream(source)!!.use { from -> relabeled.outputStream().use { from.copyTo(it) } }
                    RandomAccessFile(relabeled, "rw").use(::labelAsBt709)
                    Uri.fromFile(relabeled)
                }.getOrDefault(source)
            }
            val edited = EditedMediaItem.Builder(MediaItem.fromUri(input))
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            fun encoder(mode: Int) = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).setBitrateMode(mode).build())
                .setEnableFallback(true)
                .build()

            outFile.delete()

            // Keep the recording time (galleries sort videos by it) and location in the new file's header.
            val dateMs = if (keepDates) info.dateMs ?: fallbackDateMs else System.currentTimeMillis()
            val metadata = InAppMuxer.MetadataProvider { entries ->
                entries.removeAll { it is Mp4TimestampData || it is Mp4LocationData }
                dateMs?.let {
                    val t = Mp4TimestampData.unixTimeToMp4TimeSeconds(it)
                    entries.add(Mp4TimestampData(t, t))
                }
                info.location?.let { (lat, lon) -> entries.add(Mp4LocationData(lat, lon)) }
            }
            // One bar over both encodes below: the first takes half if a second is likely, which is when the bitrate is
        // under Android's minimum (about 2.25 bits a second per pixel), else nearly all of it. It never goes back.
        val twiceLikely = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && bitrate < outW * outH * 2.25
        var reached = 0f
        suspend fun encode(file: File, mode: Int, from: Float, to: Float) {
            val report: (Float) -> Unit = { p ->
                reached = maxOf(reached, from + (to - from) * p)
                onProgress(reached)
            }
                try {
                    export(context, edited, file, mime, encoder(mode), InAppMuxer.Factory.Builder().setMetadataProvider(metadata).build(), report)
                } catch (e: ExportException) {
                    // Media3's own muxer cannot handle every input; Android's muxer always can, just without the dates.
                    export(context, edited, file, mime, encoder(mode), null, report)
                }
                withContext(Dispatchers.IO) { removeMp4FreeSpace(file) }
            }
            encode(outFile, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, 0f, if (twiceLikely) 0.5f else 0.9f)

            // Since Android 12, phones raise a low bitrate to keep up a minimum quality, which can make a small video
            // bigger than it was. They don't do that at a constant bitrate, so such a result is encoded again that way.
            val expected = (bitrate + 128_000L) * info.durationMs / 8000
            if (info.durationMs > 0 && (outFile.length() > expected * 13 / 10 || outFile.length() >= entry.originalSize)) {
                val constant = File(outDir, "${entry.id}_constant.mp4")
                try {
                    encode(constant, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR, reached, 1f)
                    if (constant.length() < outFile.length()) constant.renameTo(outFile)
                } catch (_: ExportException) {
                    // Not every encoder can; the first result stays.
                } finally {
                    constant.delete()
                }
            }
        } finally {
            relabeled.delete() // also when compressing is canceled or fails
        }

        // Without this, videos with Display P3 colours look different once compressed (see keepMp4Colors).
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openFileDescriptor(source, "r")?.use { fd ->
                    FileInputStream(fd.fileDescriptor).use { input ->
                        RandomAccessFile(outFile, "rw").use { keepMp4Colors(input.channel, it) }
                    }
                }
            }
        }

        val outInfo = withContext(Dispatchers.IO) { runCatching { probe(context, Uri.fromFile(outFile)) }.getOrNull() }
        // AAC is copied as it is; anything else is converted to it.
        val audio = withContext(Dispatchers.IO) { audioType(context, source) }
        return CompressResult(
            outFile, MimeTypes.VIDEO_MP4, outInfo?.width ?: outW, outInfo?.height ?: outH, info.width, info.height,
            audioConverted = audio != null && audio != MimeTypes.AUDIO_AAC,
        )
    }

    private suspend fun export(
        context: Context,
        edited: EditedMediaItem,
        outFile: File,
        mime: String,
        encoderFactory: DefaultEncoderFactory,
        muxerFactory: Muxer.Factory?,
        onProgress: (Float) -> Unit,
    ) {
        outFile.delete()
        // Transformer must be created and driven from a thread with a Looper: use the main thread.
        withContext(Dispatchers.Main) {
            val done = CompletableDeferred<Unit>()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(mime)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .apply { muxerFactory?.let { setMuxerFactory(it) } }
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        done.complete(Unit)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        done.completeExceptionally(exportException)
                    }
                })
                .build()

            transformer.start(edited, outFile.absolutePath)

            val holder = ProgressHolder()
            val poller = launch {
                while (isActive) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress / 100f)
                    }
                    delay(250)
                }
            }
            try {
                done.await()
            } catch (e: CancellationException) {
                transformer.cancel()
                outFile.delete()
                throw e
            } finally {
                poller.cancel()
            }
        }
    }

    private fun even(v: Double): Int = (v.roundToInt() / 2 * 2).coerceAtLeast(2)
}
