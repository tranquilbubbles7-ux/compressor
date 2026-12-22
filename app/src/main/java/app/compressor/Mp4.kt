package app.compressor

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Takes the empty space out of an MP4. Media3's muxer sets about 400 KB aside for the file's index and leaves what it
 * doesn't use, which more than doubles a short video. The index says where the pictures and sound are in the file, so
 * those positions move up with them. A file that isn't laid out as expected is left as it is.
 */
internal fun removeMp4FreeSpace(file: File) {
    class Box(val type: String, val start: Long, val size: Long)

    val trimmed = File(file.path + ".trimmed")
    try {
        RandomAccessFile(file, "r").use { input ->
            val boxes = ArrayList<Box>()
            var pos = 0L
            while (pos < input.length()) {
                input.seek(pos)
                var size = input.readInt().toLong() and 0xffffffffL
                val type = ByteArray(4).also { input.readFully(it) }.toString(Charsets.ISO_8859_1)
                if (size == 1L) size = input.readLong() else if (size == 0L) size = input.length() - pos
                if (size < 8 || size > input.length() - pos) return
                boxes += Box(type, pos, size)
                pos += size
            }
            val free = boxes.filter { it.type == "free" }
            // Not worth rewriting the file for a few bytes.
            if (free.sumOf { it.size } < 1024) return
            fun moved(offset: Long) = offset - free.filter { it.start < offset }.sumOf { it.size }

            trimmed.outputStream().use { out ->
                for (box in boxes) {
                    if (box.type == "free") continue
                    input.seek(box.start)
                    if (box.type == "moov") {
                        val moov = ByteArray(box.size.toInt()).also { input.readFully(it) }
                        moveChunkOffsets(ByteBuffer.wrap(moov), 8, moov.size, ::moved)
                        out.write(moov)
                    } else {
                        val buffer = ByteArray(256 * 1024)
                        var left = box.size
                        while (left > 0) {
                            val n = minOf(left, buffer.size.toLong()).toInt()
                            input.readFully(buffer, 0, n)
                            out.write(buffer, 0, n)
                            left -= n
                        }
                    }
                }
            }
        }
        if (trimmed.exists()) trimmed.renameTo(file)
    } catch (_: Exception) {
        // The file as the muxer wrote it plays fine, just bigger.
    } finally {
        trimmed.delete()
    }
}

/** Rewrites the chunk positions of every track in the boxes between [from] and [to]. */
private fun moveChunkOffsets(data: ByteBuffer, from: Int, to: Int, moved: (Long) -> Long) {
    var pos = from
    while (pos + 8 <= to) {
        val size = data.getInt(pos)
        val type = String(ByteArray(4) { data.get(pos + 4 + it) }, Charsets.ISO_8859_1)
        require(size >= 8 && size <= to - pos)
        when (type) {
            "trak", "mdia", "minf", "stbl" -> moveChunkOffsets(data, pos + 8, pos + size, moved)
            // Version and flags, a count, then one position each: 4 bytes in stco, 8 in co64.
            "stco" -> repeat(data.getInt(pos + 12)) {
                val at = pos + 16 + it * 4
                data.putInt(at, moved(data.getInt(at).toLong() and 0xffffffffL).toInt())
            }
            "co64" -> repeat(data.getInt(pos + 12)) {
                val at = pos + 16 + it * 8
                data.putLong(at, moved(data.getLong(at)))
            }
        }
        pos += size
    }
}
