package app.compressor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

/** From GifFixer's WebpAnimTest (the structure checks; its sample frames aren't in this repo), plus reading frames back. */
class WebpAnimTest {
    private fun le32(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun le24(b: ByteArray, at: Int) = le32(b, at) and 0xFFFFFF

    /** RIFF size, VP8X animated flag and canvas, loop forever, and one ANMF per frame. */
    private fun checkStructure(b: ByteArray, w: Int, h: Int, frames: Int) {
        assertEquals("RIFF", String(b, 0, 4)); assertEquals("WEBP", String(b, 8, 4))
        assertEquals(b.size - 8, le32(b, 4))
        assertEquals("VP8X", String(b, 12, 4))
        assertEquals(0x02, b[20].toInt() and 0x02)
        assertEquals(w - 1, le24(b, 24)); assertEquals(h - 1, le24(b, 27))
        assertEquals("ANIM", String(b, 30, 4))
        assertEquals(0, (b[42].toInt() and 0xFF) or ((b[43].toInt() and 0xFF) shl 8))
        var p = 44; var n = 0
        while (p < b.size) {
            assertEquals("ANMF", String(b, p, 4))
            val size = le32(b, p + 4)
            assertEquals(w - 1, le24(b, p + 14)); assertEquals(h - 1, le24(b, p + 17))
            p += 8 + size + (size and 1); n++
        }
        assertEquals(b.size, p)
        assertEquals(frames, n)
    }

    /** A minimal still: a VP8 chunk with [data] (not a real picture; the container is all that's checked). */
    private fun still(data: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        val padded = data.size + (data.size and 1)
        write("RIFF".toByteArray()); write(intLe(4 + 8 + padded)); write("WEBP".toByteArray())
        write("VP8 ".toByteArray()); write(intLe(data.size)); write(data)
        if (data.size and 1 == 1) write(0)
    }.toByteArray()

    private fun intLe(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** A still with an odd-length chunk keeps its padding byte. */
    @Test fun oddChunkIsPadded() {
        val anim = WebpAnim(2, 2)
        anim.add(still(byteArrayOf(1, 2, 3, 4, 5)), 100)
        val out = ByteArrayOutputStream().also { anim.finish(it) }.toByteArray()
        checkStructure(out, 2, 2, 1)
        assertEquals(16 + 14, le32(out, 48)) // ANMF size: frame header + VP8 chunk with its pad byte
    }

    /** Frames come back as the stills that went in, with their durations. */
    @Test fun framesRoundTrip() {
        val stills = listOf(still(byteArrayOf(1, 2, 3, 4, 5)), still(byteArrayOf(9, 8, 7, 6)), still(byteArrayOf(42)))
        val durations = listOf(100, 30, 1500)
        val anim = WebpAnim(320, 240)
        stills.zip(durations).forEach { (s, d) -> anim.add(s, d) }
        val out = ByteArrayOutputStream().also { anim.finish(it) }.toByteArray()
        checkStructure(out, 320, 240, 3)
        val back = WebpAnim.frames(out)
        assertEquals(durations, back.map { it.second })
        stills.zip(back).forEach { (s, b) -> assertArrayEquals(s, b.first) }
    }
}
