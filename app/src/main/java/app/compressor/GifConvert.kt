package app.compressor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A GIF's frames as the other formats get them: whole pictures (each drawn over the one before), at the size and
 * frame rate the GIF settings ask for, one at a time so long GIFs don't fill the memory.
 */
private class GifSource(private val bytes: ByteArray, settings: GifSettings, evenSize: Boolean) {
    val srcW: Int
    val srcH: Int
    val outW: Int
    val outH: Int
    private val keep: BooleanArray
    private val delays: IntArray
    val kept: Int

    init {
        val probe = GifCodec.decoder(bytes)
        srcW = probe.width
        srcH = probe.height
        val n = probe.frameCount
        require(n > 0 && srcW > 0 && srcH > 0) { "Not a readable GIF" }
        val scale = if (settings.maxWidth in 1 until srcW) settings.maxWidth.toDouble() / srcW else 1.0
        var w = max(1, (srcW * scale).roundToInt())
        var h = max(1, (srcH * scale).roundToInt())
        // Video encoders only take even sizes.
        if (evenSize) { w = max(2, w / 2 * 2); h = max(2, h / 2 * 2) }
        outW = w
        outH = h
        // The same frame-rate cap as for GIFs: the first frame that starts in each 1/fps slot is kept, and the frames
        // dropped after it add their time to it, so the animation keeps its length.
        val slotMs = if (settings.maxFps > 0) 1000.0 / settings.maxFps else 0.0
        keep = BooleanArray(n)
        delays = IntArray(n)
        var lastKept = -1
        var lastSlot = -1L
        var start = 0L
        for (i in 0 until n) {
            probe.advance()
            val d = probe.getDelay(probe.currentFrameIndex)
            val slot = if (slotMs > 0) (start / slotMs).toLong() else i.toLong()
            if (lastKept < 0 || slot > lastSlot) {
                keep[i] = true; lastKept = i; lastSlot = slot; delays[i] = d
            } else {
                delays[lastKept] += d
            }
            start += d
        }
        kept = keep.count { it }
    }

    /** Calls [onFrame] with each kept frame, how long it shows, and how many frames were given before it. */
    fun forEach(onFrame: (Bitmap, Int, Int) -> Unit) {
        val dec = GifCodec.decoder(bytes)
        var given = 0
        for (i in keep.indices) {
            dec.advance()
            // Every frame is decoded, in order: each one is drawn over the one before.
            val raw = dec.nextFrame ?: continue
            if (!keep[i]) { raw.recycle(); continue }
            val frame = if (raw.width == outW && raw.height == outH) raw else Bitmap.createScaledBitmap(raw, outW, outH, true).also { raw.recycle() }
            try {
                onFrame(frame, delays[i], given++)
            } finally {
                frame.recycle()
            }
        }
    }
}

private fun readAll(context: Context, uri: Uri): ByteArray = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

/**
 * Sets when an MP4 says it was made, which galleries show as its date: the times in its movie, track and media
 * headers (mvhd, tkhd, mdhd). Android's MP4 writer always puts the current time there.
 */
internal fun setMp4Date(file: File, unixMs: Long) {
    val t = unixMs / 1000 + 2_082_844_800L // MP4 counts seconds from 1904
    fun walk(f: java.io.RandomAccessFile, start: Long, end: Long) {
        var pos = start
        while (pos + 8 <= end) {
            f.seek(pos)
            var size = f.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { f.readFully(it) }.toString(Charsets.US_ASCII)
            var header = 8
            if (size == 1L) { size = f.readLong(); header = 16 } else if (size == 0L) size = end - pos
            if (size < header) return
            when (type) {
                "moov", "trak", "mdia" -> walk(f, pos + header, pos + size)
                "mvhd", "tkhd", "mdhd" -> {
                    f.seek(pos + header)
                    val version = f.read()
                    f.skipBytes(3)
                    if (version == 1) { f.writeLong(t); f.writeLong(t) } else { f.writeInt(t.toInt()); f.writeInt(t.toInt()) }
                }
            }
            pos += size
        }
    }
    java.io.RandomAccessFile(file, "rw").use { walk(it, 0, it.length()) }
}

/** GIF to animated WebP: still loops, usually much smaller. Each frame is a lossy WebP picture at the image quality. */
object GifToWebp {
    fun convert(context: Context, entry: MediaEntry, source: Uri, settings: GifSettings, quality: Int, outDir: File, onProgress: (Float) -> Unit): CompressResult {
        val gif = GifSource(readAll(context, source), settings, evenSize = false)
        val anim = WebpAnim(gif.outW, gif.outH)
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        val still = ByteArrayOutputStream()
        gif.forEach { frame, delayMs, i ->
            still.reset()
            check(frame.compress(format, quality.coerceIn(1, 99), still)) { "Couldn't make a WebP frame" }
            anim.add(still.toByteArray(), delayMs)
            onProgress((i + 1f) / gif.kept)
        }
        val out = File(outDir, "${entry.id}_compressed.webp")
        out.outputStream().buffered().use { anim.finish(it) }
        return CompressResult(out, "image/webp", gif.outW, gif.outH, gif.srcW, gif.srcH)
    }
}

/**
 * GIF to MP4: the smallest, but it plays as a video (no looping, no transparency: see-through parts turn black).
 * Frames come at a steady rate, the GIF's frames repeated as long as each shows: some galleries can't play videos whose
 * frames have uneven lengths, which GIFs' timings would give.
 */
object GifToMp4 {
    private const val DEFAULT_FPS = 30

    fun convert(context: Context, entry: MediaEntry, source: Uri, settings: GifSettings, video: VideoSettings, outDir: File, onProgress: (Float) -> Unit): CompressResult {
        val gif = GifSource(readAll(context, source), settings, evenSize = true)
        val w = gif.outW
        val h = gif.outH
        val fps = if (settings.maxFps > 0) settings.maxFps else DEFAULT_FPS
        val hd = h >= 720
        val (codecName, format) = encoderFor(video.codec, w, h, fps, video.quality, hd)
        val out = File(outDir, "${entry.id}_compressed.mp4")
        val codec = MediaCodec.createByCodecName(codecName)
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()

        /** Hands the encoded video to the file; with [end], until the encoder says it's done. */
        fun drain(end: Boolean) {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    i >= 0 -> {
                        val buf = codec.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buf.position(info.offset).limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        /** Waits for room in the encoder, passing on what it has made meanwhile. */
        fun input(): Int {
            while (true) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) return i
                drain(false)
            }
        }

        val pixels = IntArray(w * h)
        var outFrames = 0L
        var timeUs = 0L
        val frameUs = 1_000_000L / fps
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            var endUs = 0L
            gif.forEach { frame, delayMs, i ->
                frame.getPixels(pixels, 0, w, 0, 0, w, h)
                endUs += delayMs * 1000L
                // This frame fills every steady-rate slot that starts while it shows. One shorter than a slot may
                // fill none: then it is skipped, as a video at that rate would, and the timing stays right.
                while (timeUs < endUs) {
                    val b = input()
                    fillYuv(codec.getInputImage(b)!!, pixels, w, h, hd)
                    codec.queueInputBuffer(b, 0, w * h * 3 / 2, outFrames * frameUs, 0)
                    outFrames++
                    timeUs = outFrames * frameUs
                    drain(false)
                }
                onProgress((i + 1f) / gif.kept)
            }
            if (outFrames == 0L) { // shorter than one slot altogether
                val b = input()
                fillYuv(codec.getInputImage(b)!!, pixels, w, h, hd)
                codec.queueInputBuffer(b, 0, w * h * 3 / 2, 0, 0)
                outFrames++
            }
            codec.queueInputBuffer(input(), 0, 0, outFrames * frameUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { if (track >= 0) muxer.stop() }
            muxer.release()
        }
        check(track >= 0 && out.length() > 0) { "Couldn't make the video" }
        return CompressResult(out, "video/mp4", w, h, gif.srcW, gif.srcH)
    }

    /** The encoder for [codec] that takes this size (else H.264, which more encoders take), and its settings. */
    private fun encoderFor(codec: VideoCodec, w: Int, h: Int, fps: Int, quality: VideoQuality, hd: Boolean): Pair<String, MediaFormat> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val mimes = if (codec == VideoCodec.HEVC) listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC) else listOf(MediaFormat.MIMETYPE_VIDEO_AVC)
        for (mime in mimes) {
            val format = MediaFormat.createVideoFormat(mime, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                // Small GIFs still get enough to look clean; HEVC needs less for the same quality.
                val bitsPerPixel = quality.bitsPerPixel * (if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 1.0 else 1.4)
                setInteger(MediaFormat.KEY_BIT_RATE, max(150_000, (bitsPerPixel * w * h * fps).toInt()))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, if (hd) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_NTSC)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            val name = list.findEncoderForFormat(format) ?: continue
            // findEncoderForFormat checks without the frame rate, which some encoders refuse to be asked about.
            return name to format
        }
        error("This phone can't make a ${w}x$h video")
    }

    /**
     * Writes [argb] into the encoder's picture: brightness for every pixel, color for every 2x2 block, in the colors
     * videos of this size are taken to use (BT.709 from 720 lines up, else BT.601). See-through pixels go over black.
     */
    private fun fillYuv(image: android.media.Image, argb: IntArray, w: Int, h: Int, hd: Boolean) {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf: ByteBuffer = yPlane.buffer
        val uBuf: ByteBuffer = uPlane.buffer
        val vBuf: ByteBuffer = vPlane.buffer
        fun rgb(c: Int): Triple<Int, Int, Int> {
            val a = c ushr 24
            var r = (c shr 16) and 0xFF
            var g = (c shr 8) and 0xFF
            var b = c and 0xFF
            if (a != 255) { r = r * a / 255; g = g * a / 255; b = b * a / 255 }
            return Triple(r, g, b)
        }
        for (y in 0 until h) {
            val row = y * yPlane.rowStride
            for (x in 0 until w) {
                val (r, g, b) = rgb(argb[y * w + x])
                val luma = if (hd) ((47 * r + 157 * g + 16 * b + 128) shr 8) + 16 else ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yBuf.put(row + x * yPlane.pixelStride, luma.coerceIn(16, 235).toByte())
            }
        }
        for (cy in 0 until h / 2) {
            for (cx in 0 until w / 2) {
                var r = 0; var g = 0; var b = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val (pr, pg, pb) = rgb(argb[(cy * 2 + dy) * w + cx * 2 + dx])
                    r += pr; g += pg; b += pb
                }
                r /= 4; g /= 4; b /= 4
                val u = if (hd) ((-26 * r - 86 * g + 112 * b + 128) shr 8) + 128 else ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = if (hd) ((112 * r - 102 * g - 10 * b + 128) shr 8) + 128 else ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                uBuf.put(cy * uPlane.rowStride + cx * uPlane.pixelStride, u.coerceIn(16, 240).toByte())
                vBuf.put(cy * vPlane.rowStride + cx * vPlane.pixelStride, v.coerceIn(16, 240).toByte())
            }
        }
    }
}
