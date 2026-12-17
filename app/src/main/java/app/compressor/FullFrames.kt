package app.compressor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.Closeable
import java.io.File

/**
 * Frames of a GIF, an animated WebP or an MP4 at their real size, made one at a time when they are shown. The players
 * also load every frame scaled down (see [GifFrames]) so scrubbing is instant, but those can be much smaller than the
 * picture: all of them have to fit in memory together.
 *
 * Frames are numbered like the [GifFrames] loaded for the same file. [decode] runs on [dispatcher], one at a time.
 */
abstract class FullFrames : Closeable {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    // The last frames made, so the one shown and the next one (made ahead) are both at hand.
    private val made = LinkedHashMap<Int, Bitmap>()

    /** Frame [i], or null if it can't be made. Blocks: call it on [dispatcher]. */
    fun decode(i: Int): Bitmap? {
        cached(i)?.let { return it }
        val b = make(i) ?: return null // only ever on the one thread of [dispatcher]
        synchronized(made) {
            made[i] = b
            // Not recycled when dropped: the screen may still be drawing it.
            while (made.size > 3) made.remove(made.keys.first())
        }
        return b
    }

    /** Frame [i] if it was made already. Quick, so it can be asked while drawing. */
    fun cached(i: Int): Bitmap? = synchronized(made) { made[i] }

    protected abstract fun make(i: Int): Bitmap?

    override fun close() {}

    companion object {
        /** For a GIF in the gallery (or anywhere a uri points). */
        fun gif(context: Context, uri: Uri): FullFrames = GifFull(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })

        /** For a GIF's result: a GIF, an animated WebP made by [WebpAnim], or an MP4 (as [GifFrames.loadResult] reads them). */
        fun result(file: File): FullFrames = when (file.extension) {
            "webp" -> WebpFull(WebpAnim.frames(file.readBytes()).map { it.first })
            "mp4" -> Mp4Full(file)
            else -> GifFull(file.readBytes())
        }
    }
}

/** Each GIF frame is drawn over the ones before, so going back means decoding again from the start; forward is one step. */
private class GifFull(private val bytes: ByteArray) : FullFrames() {
    private var dec = GifCodec.decoder(bytes)
    private var at = -1

    override fun make(i: Int): Bitmap? {
        if (i <= at) { dec = GifCodec.decoder(bytes); at = -1 }
        var frame: Bitmap? = null
        while (at < i) {
            dec.advance()
            at++
            val f = dec.nextFrame ?: return null
            if (at == i) frame = f else f.recycle()
        }
        return frame
    }
}

/** Every frame is a whole picture of its own. */
private class WebpFull(private val stills: List<ByteArray>) : FullFrames() {
    override fun make(i: Int): Bitmap? = stills.getOrNull(i)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
}

/** Only some of a long video's frames are loaded (see [GifFrames.loadResult]); frame i is the video's i * step. */
private class Mp4Full(file: File) : FullFrames() {
    private val mmr = MediaMetadataRetriever().apply { setDataSource(file.path) }
    private val step = GifFrames.videoStep(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 1)

    override fun make(i: Int): Bitmap? = runCatching { mmr.getFrameAtIndex(i * step) }.getOrNull()

    override fun close() = mmr.release()
}
