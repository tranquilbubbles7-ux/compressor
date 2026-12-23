package app.compressor

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/*
 * Many phone videos use the wider Display P3 colours. Android's video tools don't know them: the pictures are encoded
 * unchanged but labelled as ordinary BT.709, so the compressed video is shown darker and duller than the original.
 * This puts the original's label back, both in the MP4 and in the video stream's header (players read the latter).
 */

private const val BT709 = 1
/** The two kinds of P3, as video files number them. */
private val P3 = setOf(11, 12)

/** Whether the video is labeled as P3. */
internal fun hasP3Colors(video: FileChannel): Boolean =
    video.findMoov()?.let { (_, moov) -> colorTags(moov).any { it.read(moov) in P3 } } == true

/**
 * Labels a copy of a P3 video as BT.709, for compressing from. Phones that don't know P3 read it with the colour formula
 * of old standard-definition video and write the result with the new one, which shifts greens and other strong colours.
 * The pictures aren't touched; [keepMp4Colors] puts the P3 label on the result.
 */
internal fun labelAsBt709(copy: RandomAccessFile) {
    val (start, moov) = copy.channel.findMoov() ?: return
    // Some videos repeat the stream's header among the frames, and that one counts too.
    val headers = ArrayList<Pair<ByteArray, ByteArray>>()
    for (tag in colorTags(moov).filter { it.read(moov) in P3 }) {
        val before = (tag as? HeaderTag)?.let { moov.copyOfRange(it.at, it.at + it.length) }
        tag.write(moov, BT709)
        if (before != null) headers += before to moov.copyOfRange(tag.at, tag.at + tag.length)
    }
    copy.seek(start)
    copy.write(moov)
    headers.forEach { (before, after) -> copy.replaceAll(before, after) }
}

/** Writes [new] over every [old], which is as long. */
private fun RandomAccessFile.replaceAll(old: ByteArray, new: ByteArray) {
    val buffer = ByteArray(1 shl 20)
    var start = 0L
    while (start + old.size <= length()) {
        seek(start)
        val n = minOf(buffer.size.toLong(), length() - start).toInt()
        readFully(buffer, 0, n)
        for (i in 0..n - old.size) {
            if (buffer[i] != old[0] || !old.indices.all { buffer[i + it] == old[it] }) continue
            seek(start + i)
            write(new)
        }
        // Overlapping, so one that spans two reads is found.
        start += n - old.size + 1
    }
}

/** Labels [output] with [source]'s colours if Android dropped them. Anything not as expected is left alone. */
internal fun keepMp4Colors(source: FileChannel, output: RandomAccessFile) {
    val primaries = source.findMoov()?.let { (_, moov) -> colorTags(moov).firstNotNullOfOrNull { it.read(moov) } } ?: return
    if (primaries !in P3) return
    val (start, moov) = output.channel.findMoov() ?: return
    // Whatever the encoder called them: the pictures were never converted from P3.
    val tags = colorTags(moov).filter { it.read(moov).let { now -> now != null && now != primaries } }
    if (tags.isEmpty()) return
    tags.forEach { it.write(moov, primaries) }
    output.seek(start)
    output.write(moov)
}

/** The index box and where it starts. */
private fun FileChannel.findMoov(): Pair<Long, ByteArray>? {
    val header = ByteBuffer.allocate(16)
    var pos = 0L
    while (pos + 8 <= size()) {
        header.clear()
        while (header.hasRemaining() && read(header, pos + header.position()) >= 0) Unit
        var size = header.getInt(0).toLong() and 0xffffffffL
        if (size == 1L) size = header.getLong(8) else if (size == 0L) size = size() - pos
        if (size < 8 || size > size() - pos) return null
        if (header.getInt(4) == 0x6D6F6F76) { // "moov"
            if (size > 16_000_000) return null
            val box = ByteBuffer.allocate(size.toInt())
            while (box.hasRemaining() && read(box, pos + box.position()) >= 0) Unit
            return pos to box.array()
        }
        pos += size
    }
    return null
}

/** A place in the index that says which colours the video has. */
internal interface ColorTag {
    fun read(data: ByteArray): Int?
    fun write(data: ByteArray, primaries: Int)
}

/** The "colr" box: two bytes at [at]. */
private class BoxTag(val at: Int) : ColorTag {
    override fun read(data: ByteArray) = (data[at].toInt() and 0xff shl 8) or (data[at + 1].toInt() and 0xff)
    override fun write(data: ByteArray, primaries: Int) {
        data[at] = 0
        data[at + 1] = primaries.toByte()
    }
}

/** The stream's header (the sequence parameter set), [length] bytes at [at]. */
internal class HeaderTag(val at: Int, val length: Int, val hevc: Boolean) : ColorTag {
    override fun read(data: ByteArray): Int? {
        val raw = unescape(data.copyOfRange(at, at + length))
        val bit = runCatching { primariesBit(raw, hevc) }.getOrNull() ?: return null
        return Bits(raw, bit).u(8)
    }

    override fun write(data: ByteArray, primaries: Int) {
        val raw = unescape(data.copyOfRange(at, at + length))
        val bit = primariesBit(raw, hevc) ?: return
        for (i in 0 until 8) {
            val mask = 0x80 ushr ((bit + i) % 8)
            val byte = raw[(bit + i) / 8].toInt()
            raw[(bit + i) / 8] = (if (primaries shr (7 - i) and 1 == 1) byte or mask else byte and mask.inv()).toByte()
        }
        val new = escape(raw)
        // The boxes around it say how long it is.
        if (new.size == length) new.copyInto(data, at)
    }
}

/** Every colour label of the video tracks in a "moov" box. */
internal fun colorTags(moov: ByteArray): List<ColorTag> {
    val data = ByteBuffer.wrap(moov)
    val tags = ArrayList<ColorTag>()
    fun short(at: Int) = data.getShort(at).toInt() and 0xffff
    fun walk(from: Int, to: Int) {
        var pos = from
        while (pos + 8 <= to) {
            val size = data.getInt(pos)
            if (size < 8 || size > to - pos) return
            val body = pos + 8
            when (String(moov, pos + 4, 4, Charsets.ISO_8859_1)) {
                "trak", "mdia", "minf", "stbl" -> walk(body, pos + size)
                // Version, flags and a count come before the entries.
                "stsd" -> walk(body + 8, pos + size)
                // A video entry's own fields come before its boxes.
                "avc1", "avc3", "hvc1", "hev1" -> walk(body + 78, pos + size)
                "colr" -> if (String(moov, body, 4, Charsets.ISO_8859_1) == "nclx") tags += BoxTag(body + 4)
                "avcC" -> {
                    var at = body + 6
                    repeat(moov[body + 5].toInt() and 31) {
                        tags += HeaderTag(at + 2, short(at), hevc = false)
                        at += 2 + short(at)
                    }
                }
                "hvcC" -> {
                    var at = body + 23
                    repeat(moov[body + 22].toInt() and 0xff) {
                        val type = moov[at].toInt() and 63
                        val count = short(at + 1)
                        at += 3
                        repeat(count) {
                            if (type == 33) tags += HeaderTag(at + 2, short(at), hevc = true)
                            at += 2 + short(at)
                        }
                    }
                }
            }
            pos += size
        }
    }
    walk(8, moov.size)
    return tags
}

/** Streams put a 3 after two zero bytes so their data never looks like the start of a new part. */
private fun unescape(data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    var n = 0
    var zeros = 0
    for (b in data) {
        if (zeros >= 2 && b.toInt() == 3) {
            zeros = 0
            continue
        }
        out[n++] = b
        zeros = if (b.toInt() == 0) zeros + 1 else 0
    }
    return out.copyOf(n)
}

private fun escape(data: ByteArray): ByteArray {
    val out = java.io.ByteArrayOutputStream(data.size + 8)
    var zeros = 0
    for (b in data) {
        if (zeros >= 2 && (b.toInt() and 0xff) <= 3) {
            out.write(3)
            zeros = 0
        }
        out.write(b.toInt())
        zeros = if (b.toInt() == 0) zeros + 1 else 0
    }
    return out.toByteArray()
}

private class Bits(val data: ByteArray, var pos: Int = 0) {
    fun flag(): Boolean = (data[pos / 8].toInt() and (0x80 ushr (pos % 8)) != 0).also { pos++ }

    fun u(n: Int): Int {
        var v = 0
        repeat(n) { v = (v shl 1) or (if (flag()) 1 else 0) }
        return v
    }

    fun skip(n: Int) {
        pos += n
    }

    /** A number stored in as many bits as it needs (Exp-Golomb). */
    fun ue(): Int {
        var zeros = 0
        while (!flag()) require(++zeros < 31)
        return (1 shl zeros) - 1 + u(zeros)
    }

    fun se(): Int = ue().let { if (it % 2 == 1) (it + 1) / 2 else -(it / 2) }
}

/**
 * Where the eight bits naming the colours start in a sequence parameter set, or null if it doesn't name them. The
 * fields before them have to be read one by one, as their lengths vary (H.264 7.3.2.1, H.265 7.3.2.2).
 */
private fun primariesBit(sps: ByteArray, hevc: Boolean): Int? {
    val b = Bits(sps)
    if (hevc) b.skipToHevcVui() else b.skipToAvcVui()
    if (!b.flag()) return null // no VUI, the part that describes the picture
    if (b.flag() && b.u(8) == 255) b.skip(32) // pixel shape
    if (b.flag()) b.skip(1) // overscan
    if (!b.flag()) return null
    b.skip(4) // video format and range
    if (!b.flag()) return null
    return b.pos
}

private fun Bits.skipToAvcVui() {
    skip(8) // NAL header
    val profile = u(8)
    skip(16)
    ue()
    if (profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128)) {
        val chroma = ue()
        if (chroma == 3) skip(1)
        ue(); ue(); skip(1)
        if (flag()) for (i in 0 until if (chroma == 3) 12 else 8) {
            if (!flag()) continue
            var last = 8
            var next = 8
            for (j in 0 until if (i < 6) 16 else 64) {
                if (next != 0) next = (last + se() + 256) % 256
                if (next != 0) last = next
            }
        }
    }
    ue()
    when (ue()) {
        0 -> ue()
        1 -> {
            skip(1); se(); se()
            repeat(ue()) { se() }
        }
    }
    ue(); skip(1); ue(); ue()
    if (!flag()) skip(1)
    skip(1)
    if (flag()) repeat(4) { ue() } // cropping
}

private fun Bits.skipToHevcVui() {
    skip(16 + 4) // NAL header, video parameter set
    val layers = u(3)
    skip(1)
    // Profile and level, of the whole stream and then of its layers.
    skip(96)
    val present = List(layers) { flag() to flag() }
    if (layers > 0) skip(2 * (8 - layers))
    for ((profile, level) in present) skip((if (profile) 88 else 0) + (if (level) 8 else 0))
    ue()
    if (ue() == 3) skip(1)
    ue(); ue()
    if (flag()) repeat(4) { ue() } // cropping
    ue(); ue()
    val pocBits = ue() + 4
    val eachLayer = flag()
    repeat(if (eachLayer) layers + 1 else 1) { ue(); ue(); ue() }
    repeat(6) { ue() }
    if (flag() && flag()) for (size in 0..3) for (matrix in 0 until 6 step if (size == 3) 3 else 1) {
        if (!flag()) ue() else {
            if (size > 1) se()
            repeat(minOf(64, 1 shl (4 + size * 2))) { se() }
        }
    }
    skip(2)
    if (flag()) {
        skip(8); ue(); ue(); skip(1)
    }
    // Sets of reference pictures. One may be told by how it differs from the one before.
    var before = 0
    repeat(ue()) { i ->
        before = if (i > 0 && flag()) {
            skip(1); ue()
            (0..before).count { flag() || flag() }
        } else {
            val count = ue() + ue()
            repeat(count) { ue(); skip(1) }
            count
        }
    }
    if (flag()) repeat(ue()) { skip(pocBits + 1) }
    skip(2)
}
