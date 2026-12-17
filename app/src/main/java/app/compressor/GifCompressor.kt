package app.compressor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Decoded GIF: full (composited) frames and how long each one shows. */
class GifFrames(val frames: List<Bitmap>, val delaysMs: IntArray, val width: Int, val height: Int, val loopCount: Int) {
    val durationMs: Long = delaysMs.sumOf { it.toLong() }

    /** Frame showing at [timeMs] into the animation. */
    fun frameAt(timeMs: Long): Int {
        var t = 0L
        for (i in delaysMs.indices) {
            t += delaysMs[i]
            if (timeMs < t) return i
        }
        return delaysMs.lastIndex
    }

    /** Start time of frame [i]. */
    fun startOf(i: Int): Long = (0 until i).sumOf { delaysMs[it].toLong() }

    companion object {
        /**
         * Decodes every frame, scaled down so all of them together use at most [budgetBytes] (and no side is
         * larger than [maxSide]). Used to play and scrub GIFs in the viewer and comparison.
         */
        fun load(context: Context, uri: Uri, budgetBytes: Long = 96L * 1024 * 1024, maxSide: Int = 1440): GifFrames {
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val dec = GifCodec.decoder(bytes)
            val w = dec.width
            val h = dec.height
            val n = dec.frameCount
            val full = n.toLong() * w * h * 4
            val s = min(1.0, min(sqrt(budgetBytes.toDouble() / full), maxSide.toDouble() / max(w, h)))
            val tw = max(1, (w * s).roundToInt())
            val th = max(1, (h * s).roundToInt())
            val frames = ArrayList<Bitmap>(n)
            val delays = IntArray(n)
            for (i in 0 until n) {
                dec.advance()
                delays[i] = dec.getDelay(dec.currentFrameIndex)
                val f = dec.nextFrame ?: break
                frames += if (tw == w && th == h) f else Bitmap.createScaledBitmap(f, tw, th, true).also { f.recycle() }
            }
            return GifFrames(frames, delays.copyOf(frames.size), w, h, dec.netscapeLoopCount)
        }

        /** Like [load], for a GIF's result: a GIF, an animated WebP made by [WebpAnim], or an MP4. */
        fun loadResult(context: Context, file: File, budgetBytes: Long = 96L * 1024 * 1024, maxSide: Int = 1440): GifFrames = when (file.extension) {
            "webp" -> {
                val stills = WebpAnim.frames(file.readBytes())
                require(stills.isNotEmpty()) { "No frames" }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(stills[0].first, 0, stills[0].first.size, bounds)
                val (tw, th) = fit(bounds.outWidth, bounds.outHeight, stills.size, budgetBytes, maxSide)
                val frames = stills.map { (bytes, _) ->
                    val f = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("Couldn't read a WebP frame")
                    if (f.width == tw && f.height == th) f else Bitmap.createScaledBitmap(f, tw, th, true).also { f.recycle() }
                }
                GifFrames(frames, stills.map { it.second }.toIntArray(), bounds.outWidth, bounds.outHeight, 0)
            }
            "mp4" -> {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.path)
                    fun number(key: Int) = mmr.extractMetadata(key)?.toLongOrNull() ?: 0L
                    val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                    val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                    val count = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT).toInt()
                    val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    require(w > 0 && h > 0 && count > 0) { "Couldn't read the video" }
                    // At most this many, spread evenly: frames are read one at a time, which takes a moment each.
                    val step = videoStep(count)
                    val picked = (0 until count step step).toList()
                    val (tw, th) = fit(w, h, picked.size, budgetBytes, maxSide)
                    val frames = picked.map { i ->
                        val f = mmr.getFrameAtIndex(i) ?: error("Couldn't read a video frame")
                        if (f.width == tw && f.height == th) f else Bitmap.createScaledBitmap(f, tw, th, true).also { f.recycle() }
                    }
                    val each = (duration / picked.size).toInt().coerceAtLeast(1)
                    GifFrames(frames, IntArray(frames.size) { each }, w, h, 0)
                } finally {
                    mmr.release()
                }
            }
            else -> load(context, Uri.fromFile(file), budgetBytes, maxSide)
        }

        private const val MAX_VIDEO_FRAMES = 200

        /** Every how many of a video's frames one is loaded, so at most [MAX_VIDEO_FRAMES] are. */
        fun videoStep(count: Int): Int = ((count + MAX_VIDEO_FRAMES - 1) / MAX_VIDEO_FRAMES).coerceAtLeast(1)

        /** The size [n] frames of [w] x [h] are shown at, to stay within [budgetBytes] and [maxSide]. */
        private fun fit(w: Int, h: Int, n: Int, budgetBytes: Long, maxSide: Int): Pair<Int, Int> {
            val s = min(1.0, min(sqrt(budgetBytes.toDouble() / (n.toLong() * w * h * 4)), maxSide.toDouble() / max(w, h)))
            return max(1, (w * s).roundToInt()) to max(1, (h * s).roundToInt())
        }
    }
}

/** GIF re-encoder: fewer colors, optional resize and frame-rate cap, and only the changed part of each frame. */
object GifCompressor {

    fun compress(context: Context, entry: MediaEntry, source: Uri, settings: GifSettings, outDir: File, onProgress: (Float) -> Unit): CompressResult {
        val bytes = context.contentResolver.openInputStream(source)!!.use { it.readBytes() }
        val probe = GifCodec.decoder(bytes)
        val srcW = probe.width
        val srcH = probe.height
        val n = probe.frameCount
        require(n > 0 && srcW > 0 && srcH > 0) { "Not a readable GIF" }

        val scale = if (settings.maxWidth in 1 until srcW) settings.maxWidth.toDouble() / srcW else 1.0
        val outW = max(1, (srcW * scale).roundToInt())
        val outH = max(1, (srcH * scale).roundToInt())
        // Frame-rate cap: keep the first frame that starts in each 1/fps time slot.
        val slotMs = if (settings.maxFps > 0) 1000.0 / settings.maxFps else 0.0

        // Pass 1: choose which frames to keep (frame-rate cap), sample colors and look for transparency.
        val keep = BooleanArray(n)
        val delays = IntArray(n)
        val sampleEvery = max(1, n / 16)
        var nextSample = 0
        val samples = IntArrayList()
        var transparent = false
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
                // Dropped: its time goes to the frame before it, so the animation keeps its length.
                delays[lastKept] += d
            }
            start += d
            // Every frame must be decoded in order: each one is drawn on top of the one before.
            val raw = probe.nextFrame ?: continue
            // Counted from the last sampled frame: at fixed positions the frame-rate cap could drop most of them.
            val sample = keep[i] && i >= nextSample
            if (!sample && (!keep[i] || transparent)) { raw.recycle(); continue }
            val frame = scaled(raw, outW, outH)
            val px = IntArray(outW * outH)
            frame.getPixels(px, 0, outW, 0, 0, outW, outH)
            frame.recycle()
            if (!transparent) transparent = px.any { (it ushr 24) < 128 }
            if (sample) {
                nextSample = i + sampleEvery
                val step = max(1, px.size / 20_000)
                var j = 0
                while (j < px.size) {
                    if ((px[j] ushr 24) >= 128) samples.add(px[j])
                    j += step
                }
            }
        }
        onProgress(0.1f)

        // One shared palette; the last slot is reserved for "transparent / unchanged".
        val colors = settings.colors.coerceIn(4, 256)
        val palette = Palette.medianCut(samples.toArray(), colors - 1)
        val tableBits = max(1, 32 - Integer.numberOfLeadingZeros(colors - 1))
        val tableSize = 1 shl tableBits
        val transparentIndex = colors - 1

        // Pass 2: encode.
        val outFile = File(outDir, "${entry.id}_compressed.gif")
        val dec = GifCodec.decoder(bytes)
        BufferedOutputStream(outFile.outputStream(), 1 shl 16).use { out ->
            val gif = GifWriter(out, outW, outH, palette, tableBits, tableSize)
            gif.header(dec.netscapeLoopCount)
            val canvas = IntArray(outW * outH) { -1 } // palette index currently shown per pixel
            val idx = IntArray(outW * outH)
            val px = IntArray(outW * outH)
            for (i in 0 until n) {
                dec.advance()
                val raw = dec.nextFrame ?: continue
                if (!keep[i]) { raw.recycle(); continue }
                val frame = scaled(raw, outW, outH)
                frame.getPixels(px, 0, outW, 0, 0, outW, outH)
                frame.recycle()
                for (p in px.indices) {
                    val c = px[p]
                    idx[p] = if ((c ushr 24) < 128) transparentIndex else palette.indexOf(c)
                }
                val delayCs = ((delays[i] + 5) / 10).coerceAtLeast(2)
                if (transparent) {
                    // Pixels can turn transparent, which "draw on top" frames can't express: send whole frames.
                    gif.frame(idx, 0, 0, outW, outH, outW, delayCs, disposal = 2, transparentIndex)
                } else {
                    // Only the rectangle that changed, with unchanged pixels left transparent (compresses better).
                    var x0 = outW; var y0 = outH; var x1 = -1; var y1 = -1
                    for (y in 0 until outH) {
                        val row = y * outW
                        for (x in 0 until outW) {
                            if (idx[row + x] != canvas[row + x]) {
                                if (x < x0) x0 = x
                                if (x > x1) x1 = x
                                if (y < y0) y0 = y
                                if (y > y1) y1 = y
                            }
                        }
                    }
                    if (x1 < 0) { x0 = 0; y0 = 0; x1 = 0; y1 = 0 } // nothing changed: a 1-pixel frame keeps the timing
                    val rw = x1 - x0 + 1
                    val rh = y1 - y0 + 1
                    val region = IntArray(rw * rh)
                    for (y in 0 until rh) {
                        for (x in 0 until rw) {
                            val p = (y0 + y) * outW + x0 + x
                            region[y * rw + x] = if (canvas[p] == idx[p]) transparentIndex else idx[p]
                            canvas[p] = idx[p]
                        }
                    }
                    gif.frame(region, x0, y0, rw, rh, rw, delayCs, disposal = 1, transparentIndex)
                }
                onProgress(0.1f + 0.9f * (i + 1) / n)
            }
            gif.finish()
        }
        return CompressResult(outFile, "image/gif", outW, outH, srcW, srcH)
    }

    private fun scaled(b: Bitmap, w: Int, h: Int): Bitmap =
        if (b.width == w && b.height == h) b else Bitmap.createScaledBitmap(b, w, h, true).also { if (it !== b) b.recycle() }
}

internal object GifCodec {
    fun decoder(bytes: ByteArray): StandardGifDecoder {
        val header = GifHeaderParser().setData(bytes).parseHeader()
        require(header.status == GifDecoder.STATUS_OK && header.numFrames > 0) { "Not a readable GIF" }
        return StandardGifDecoder(SimpleBitmapProvider, header, ByteBuffer.wrap(bytes), 1).apply {
            setDefaultBitmapConfig(Bitmap.Config.ARGB_8888)
        }
    }

    private object SimpleBitmapProvider : GifDecoder.BitmapProvider {
        override fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap = Bitmap.createBitmap(width, height, config)
        override fun release(bitmap: Bitmap) {}
        override fun obtainByteArray(size: Int) = ByteArray(size)
        override fun release(bytes: ByteArray) {}
        override fun obtainIntArray(size: Int) = IntArray(size)
        override fun release(array: IntArray) {}
    }
}

/** Fixed color table with a fast nearest-color lookup (on 15-bit color). */
internal class Palette(val rgb: IntArray) {
    private val lut = IntArray(32768) { -1 }

    fun indexOf(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
        val cached = lut[key]
        if (cached >= 0) return cached
        val cr = (r and 0xF8) or 4
        val cg = (g and 0xF8) or 4
        val cb = (b and 0xF8) or 4
        var best = 0
        var bestD = Int.MAX_VALUE
        for (i in rgb.indices) {
            val c = rgb[i]
            val dr = ((c shr 16) and 0xFF) - cr
            val dg = ((c shr 8) and 0xFF) - cg
            val db = (c and 0xFF) - cb
            // Weighted toward green, roughly how the eye sees differences.
            val d = 2 * dr * dr + 4 * dg * dg + 3 * db * db
            if (d < bestD) { bestD = d; best = i }
        }
        lut[key] = best
        return best
    }

    companion object {
        /** Median cut: repeatedly splits the box with the widest color range at its median. */
        fun medianCut(samples: IntArray, maxColors: Int): Palette {
            if (samples.isEmpty()) return Palette(intArrayOf(0x000000))
            val boxes = ArrayList<IntArray>()
            boxes += samples
            while (boxes.size < maxColors) {
                var bi = -1
                var bestRange = 0
                var bestCh = 0
                for (i in boxes.indices) {
                    val box = boxes[i]
                    if (box.size < 2) continue
                    for (ch in 0..2) {
                        val shift = 16 - ch * 8
                        var lo = 255; var hi = 0
                        for (c in box) {
                            val v = (c shr shift) and 0xFF
                            if (v < lo) lo = v
                            if (v > hi) hi = v
                        }
                        val range = (hi - lo) * (if (ch == 1) 4 else if (ch == 0) 2 else 3)
                        if (range > bestRange) { bestRange = range; bi = i; bestCh = ch }
                    }
                }
                if (bi < 0) break
                val shift = 16 - bestCh * 8
                val sorted = boxes[bi].sortedBy { (it shr shift) and 0xFF }.toIntArray()
                val mid = sorted.size / 2
                boxes[bi] = sorted.copyOfRange(0, mid)
                boxes += sorted.copyOfRange(mid, sorted.size)
            }
            val rgb = IntArray(boxes.size) { i ->
                val box = boxes[i]
                var r = 0L; var g = 0L; var b = 0L
                for (c in box) { r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF }
                val k = max(1, box.size)
                (((r / k).toInt()) shl 16) or (((g / k).toInt()) shl 8) or (b / k).toInt()
            }
            return Palette(rgb)
        }
    }
}

/** Minimal GIF89a writer: global palette, looping, and LZW-compressed frames. */
private class GifWriter(
    private val out: OutputStream,
    private val width: Int,
    private val height: Int,
    private val palette: Palette,
    private val tableBits: Int,
    private val tableSize: Int,
) {
    fun header(loopCount: Int) {
        out.write("GIF89a".toByteArray())
        short(width); short(height)
        out.write(0x80 or (7 shl 4) or (tableBits - 1)) // global color table, 8-bit color resolution
        out.write(0); out.write(0)
        for (i in 0 until tableSize) {
            val c = if (i < palette.rgb.size) palette.rgb[i] else 0
            out.write((c shr 16) and 0xFF); out.write((c shr 8) and 0xFF); out.write(c and 0xFF)
        }
        // -1 means the original played once: no loop block.
        if (loopCount >= 0) {
            out.write(0x21); out.write(0xFF); out.write(11)
            out.write("NETSCAPE2.0".toByteArray())
            out.write(3); out.write(1); short(loopCount); out.write(0)
        }
    }

    fun frame(indices: IntArray, x: Int, y: Int, w: Int, h: Int, stride: Int, delayCs: Int, disposal: Int, transparentIndex: Int) {
        // Graphic control extension: timing, disposal and the transparent color.
        out.write(0x21); out.write(0xF9); out.write(4)
        out.write((disposal shl 2) or 1)
        short(delayCs)
        out.write(transparentIndex)
        out.write(0)
        // Image descriptor.
        out.write(0x2C)
        short(x); short(y); short(w); short(h)
        out.write(0)
        lzw(indices, w * h)
    }

    fun finish() {
        out.write(0x3B)
        out.flush()
    }

    private fun short(v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
    }

    private fun lzw(pixels: IntArray, count: Int) {
        val minCodeSize = max(2, tableBits)
        out.write(minCodeSize)
        val bits = BitPacker(out)
        val clear = 1 shl minCodeSize
        val eoi = clear + 1
        var codeSize = minCodeSize + 1
        var next = eoi + 1
        val keys = IntArray(HASH) { -1 }
        val codes = IntArray(HASH)

        fun reset() {
            keys.fill(-1)
            next = eoi + 1
        }

        bits.write(clear, codeSize)
        var prefix = pixels[0]
        for (i in 1 until count) {
            val c = pixels[i]
            val key = (prefix shl 8) or c
            var h = (key * -0x61c88647) ushr (32 - HASH_BITS)
            var found = -1
            while (keys[h] != -1) {
                if (keys[h] == key) { found = codes[h]; break }
                h = (h + 1) and (HASH - 1)
            }
            if (found >= 0) {
                prefix = found
                continue
            }
            bits.write(prefix, codeSize)
            if (next > (1 shl codeSize) - 1 && codeSize < 12) codeSize++
            if (next < 4096) {
                keys[h] = key
                codes[h] = next
                next++
            } else {
                bits.write(clear, codeSize)
                reset()
                codeSize = minCodeSize + 1
            }
            prefix = c
        }
        bits.write(prefix, codeSize)
        if (next > (1 shl codeSize) - 1 && codeSize < 12) codeSize++
        bits.write(eoi, codeSize)
        bits.finish()
    }

    private companion object {
        const val HASH_BITS = 13
        const val HASH = 1 shl HASH_BITS
    }
}

/** Packs variable-length codes into bytes and writes them as GIF data sub-blocks (max 255 bytes each). */
private class BitPacker(private val out: OutputStream) {
    private val block = ByteArray(255)
    private var blockLen = 0
    private var acc = 0
    private var accBits = 0

    fun write(code: Int, size: Int) {
        acc = acc or (code shl accBits)
        accBits += size
        while (accBits >= 8) {
            byte(acc and 0xFF)
            acc = acc ushr 8
            accBits -= 8
        }
    }

    private fun byte(b: Int) {
        block[blockLen++] = b.toByte()
        if (blockLen == 255) flush()
    }

    private fun flush() {
        if (blockLen > 0) {
            out.write(blockLen)
            out.write(block, 0, blockLen)
            blockLen = 0
        }
    }

    fun finish() {
        if (accBits > 0) byte(acc and 0xFF)
        acc = 0; accBits = 0
        flush()
        out.write(0) // block terminator
    }
}

private class IntArrayList {
    private var data = IntArray(1024)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun toArray(): IntArray = data.copyOf(size)
}
