package app.compressor

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a picture looks like, small enough to compare thousands: its average brightness in each cell of a
 * [GRID] x [GRID] grid, and its color in a coarser one. Videos and GIFs have this for a few moments of their length.
 */
class Fingerprint(
    /** Size in pixels, as displayed. */
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frames: List<Frame>,
    /** Read the quick way: only good enough to tell which files need a proper look. */
    val rough: Boolean = false,
) {
    /** Brightness and color differences, in 1/[UNIT] of a 0-255 step (but whole steps, so each is saved as one byte). */
    class Frame(val luma: ShortArray, val chroma: ShortArray) {
        val mean = luma.average() / UNIT
        val contrast = sqrt(luma.sumOf { (it / UNIT - mean) * (it / UNIT - mean) } / luma.size)
    }

    val middle: Frame get() = frames[frames.size / 2]
    val shortSide: Int get() = min(width, height)

    fun toBytes(): ByteArray = ByteBuffer.allocate(20 + frames.size * (GRID * GRID + 2 * COLORS * COLORS)).apply {
        putInt(width).putInt(height).putLong(durationMs).putInt(frames.size)
        for (f in frames) {
            for (v in f.luma) put((v / STEP).toByte())
            for (v in f.chroma) put((v / STEP).toByte())
        }
    }.array()

    companion object {
        const val GRID = 32
        const val COLORS = 8
        const val UNIT = 64.0
        private const val STEP = 64

        fun fromBytes(bytes: ByteArray, rough: Boolean): Fingerprint = ByteBuffer.wrap(bytes).let { b ->
            Fingerprint(b.getInt(), b.getInt(), b.getLong(), List(b.getInt()) {
                Frame(
                    ShortArray(GRID * GRID) { ((b.get().toInt() and 0xFF) * STEP).toShort() },
                    ShortArray(2 * COLORS * COLORS) { (b.get() * STEP).toShort() },
                )
            }, rough)
        }

        fun frame(bitmap: Bitmap): Frame {
            val (r, g, b) = cells(bitmap, GRID)
            val chroma = FloatArray(2 * COLORS * COLORS)
            val k = GRID / COLORS
            for (i in r.indices) {
                val c = i / GRID / k * COLORS + i % GRID / k
                val y = luma(r[i], g[i], b[i])
                chroma[2 * c] += (b[i] - y) / (k * k)
                chroma[2 * c + 1] += (r[i] - y) / (k * k)
            }
            return Frame(ShortArray(r.size) { whole(luma(r[it], g[it], b[it]), 0, 255) }, ShortArray(chroma.size) { whole(chroma[it], -128, 127) })
        }

        /** Only the brightness, in an [n] x [n] grid. */
        fun fine(bitmap: Bitmap, n: Int): ShortArray {
            val (r, g, b) = cells(bitmap, n)
            return ShortArray(r.size) { pack(luma(r[it], g[it], b[it])) }
        }

        private fun whole(v: Float, min: Int, max: Int) = (v.roundToInt().coerceIn(min, max) * STEP).toShort()
        private fun pack(v: Float) = (v * UNIT).toInt().toShort()
        private fun luma(r: Float, g: Float, b: Float) = 0.299f * r + 0.587f * g + 0.114f * b

        /**
         * Average red, green and blue per cell, splitting pixels that lie across an edge exactly: otherwise a resized
         * copy differs at every sharp edge, as much as a photo taken a moment later does. Needs at least [n] pixels a side.
         */
        private fun cells(bitmap: Bitmap, n: Int): List<FloatArray> {
            val w = bitmap.width
            val h = bitmap.height
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            val out = List(3) { FloatArray(n * n) }
            val row = List(3) { FloatArray(n) }
            // For each pixel along a side: its first cell, and how much of it lies in that one (the rest is in the next).
            fun firstCell(size: Int) = IntArray(size) { (it.toLong() * n / size).toInt() }
            fun share(size: Int, first: IntArray) = FloatArray(size) { min(1f, (first[it] + 1).toFloat() * size / n - it) }
            val cx = firstCell(w)
            val fx = share(w, cx)
            val cy = firstCell(h)
            val fy = share(h, cy)
            val area = n.toFloat() * n / (w.toFloat() * h)
            for (y in 0 until h) {
                for (r in row) r.fill(0f)
                for (x in 0 until w) {
                    val c = px[y * w + x]
                    val a = c ushr 24
                    val i = cx[x]
                    val f = fx[x]
                    for (ch in 0..2) {
                        var v = ((c shr (16 - 8 * ch)) and 0xFF).toFloat()
                        if (a != 255) v = (v * a + 255f * (255 - a)) / 255f // transparent parts count as white
                        row[ch][i] += v * f
                        if (f < 1f && i + 1 < n) row[ch][i + 1] += v * (1f - f)
                    }
                }
                val j = cy[y]
                val f = fy[y]
                for (ch in 0..2) for (i in 0 until n) {
                    val v = row[ch][i] * area
                    out[ch][j * n + i] += v * f
                    if (f < 1f && j + 1 < n) out[ch][(j + 1) * n + i] += v * (1f - f)
                }
            }
            return out
        }
    }
}

/**
 * Finds the same picture or video saved in different sizes or qualities. The limits were measured on photos: copies down
 * to a third of the size at low quality stay below them, shots taken a moment apart (moved by 1%) are above them.
 */
object SimilarFinder {
    private const val FINE = 128
    private const val MAX_MEAN = 2.5
    private const val MAX_COLOR = 4.0
    private const val MIN_CORRELATION = 0.95

    /** Like [MAX_MEAN], for the previews cameras store in photos: those are tiny, and processed differently. */
    private const val ROUGH_MEAN = 10.0

    /** Pictures with less contrast are practically blank, and all alike. */
    private const val MIN_CONTRAST = 4.0
    private const val MAX_DURATION_DIFFERENCE = 500L
    private val MOMENTS = listOf(0.15, 0.5, 0.85)

    private val CORES = Runtime.getRuntime().availableProcessors()
    private val PICTURES_AT_ONCE = CORES.coerceIn(2, 8)
    /** Phones can only decode a few videos at the same time. */
    private val VIDEOS_AT_ONCE = (CORES / 2).coerceIn(2, 4)

    private class Entry(val item: LibraryItem, val print: Fingerprint) {
        val moves = item.isGif || item.durationMs > 0
        /** Whether it is known that this needs a proper look, or already had one. */
        var settled = !print.rough
    }

    private val BEST_FIRST = compareByDescending<Entry> { it.print.width.toLong() * it.print.height }
        .thenByDescending { it.item.size }.thenBy { it.item.date }

    /** [content] tells which files are byte-for-byte the same; only one of each is looked at. */
    suspend fun find(
        context: Context,
        items: List<LibraryItem>,
        content: Map<Uri, String>,
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup> = withContext(Dispatchers.Default) {
        FingerprintStore(context).use { store ->
            val copies = items.groupBy { content[it.uri] ?: it.uri.toString() }
            val (videos, pictures) = copies.values.map { it.first() }.partition { it.durationMs > 0 }
            // Opening videos is slow, and only ones of the same length can be the same.
            val todo = pictures + sameLength(videos)
            val known = runCatching { store.load() }.getOrDefault(emptyMap())
            // How much of the bar each step gets. Reading a file that was never read is by far the slowest part; once
            // most were read before, comparing them takes most of the time, and more so the more there are.
            val unread = todo.count { known[FingerprintStore.key(it)] == null }.toFloat() / todo.size.coerceAtLeast(1)
            val readEnd = 0.1f + 0.5f * unread
            val rest = 1f - readEnd
            val firstLookEnd = readEnd + 0.35f * rest
            val fullReadEnd = firstLookEnd + 0.1f * rest
            val candidatesEnd = fullReadEnd + 0.35f * rest
            fun between(start: Float, end: Float) = { p: Float -> onProgress(start + (end - start) * p) }
            /** Reads [files] while the progress goes from [start] to [end]. */
            suspend fun readAll(files: List<LibraryItem>, start: Float, end: Float, rough: Boolean): List<Entry> {
                val done = AtomicInteger()
                fun entry(item: LibraryItem): Entry? {
                    val print = known[FingerprintStore.key(item)]?.takeIf { rough || !it.rough }
                        ?: read(context, item, rough)?.also { runCatching { store.save(item, it) } }
                    onProgress(start + (end - start) * done.incrementAndGet() / files.size)
                    return print?.let { Entry(item, it) }
                }
                val (moving, still) = files.partition { it.durationMs > 0 }
                return (parallel(still, PICTURES_AT_ONCE, ::entry) + parallel(moving, VIDEOS_AT_ONCE, ::entry)).filterNotNull()
                    .also { onProgress(end) }
            }
            // Most files look like no other, which a quick look at each can already tell.
            val first = readAll(todo, 0f, readEnd, rough = true)
            val unsure = maybeSimilar(first, between(readEnd, firstLookEnd))
            val entries = first.filter { !it.print.rough } + readAll(unsure.map { it.item }, firstLookEnd, fullReadEnd, rough = false)

            val sets = connected(candidates(entries, between(fullReadEnd, candidatesEnd)))
            val checked = AtomicInteger()
            val groups = parallel(sets, PICTURES_AT_ONCE) { set ->
                split(context, store, set).also { onProgress(candidatesEnd + (1 - candidatesEnd) * checked.incrementAndGet() / sets.size) }
            }.flatten()
            runCatching { store.keepOnly(items) }

            groups.map { g ->
                val all = g.flatMap { e ->
                    copies.getValue(content[e.item.uri] ?: e.item.uri.toString())
                        .map { it.copy(width = e.print.width, height = e.print.height) }.sortedWith(DuplicateFinder.OLDEST_FIRST)
                }
                DuplicateGroup("similar ${all.first().uri}", all, similar = true)
            }
        }
    }

    /** The roughly read entries that may look like another one. The limits are wide, so that none are missed. */
    private suspend fun maybeSimilar(entries: List<Entry>, onProgress: (Float) -> Unit): List<Entry> {
        fun check(a: Entry, b: Entry, same: (Fingerprint.Frame, Fingerprint.Frame) -> Boolean) {
            if (a.settled && b.settled || !sameShape(a, b) || !same(a.print.middle, b.print.middle)) return
            a.settled = true
            b.settled = true
        }
        val (videos, pictures) = entries.filter { !it.item.isGif }.partition { it.moves }
        val videoShare = videos.size.toFloat() / (videos.size + pictures.size).coerceAtLeast(1)
        pairsWithin(videos, MAX_DURATION_DIFFERENCE.toDouble(), { it.print.durationMs.toDouble() }, { onProgress(videoShare * it) }) { a, b ->
            check(a, b) { p, q -> min(p.contrast, q.contrast) < MIN_CONTRAST || correlation(p, q) >= MIN_CORRELATION }
        }
        pairsWithin(pictures, ROUGH_MEAN, { it.print.middle.mean }, { onProgress(videoShare + (1 - videoShare) * it) }) { a, b -> check(a, b) { p, q -> closeLuma(p, q, ROUGH_MEAN) } }
        return entries.filter { it.print.rough && it.settled }
    }

    /** Which entries look the same at first sight. */
    private suspend fun candidates(entries: List<Entry>, onProgress: (Float) -> Unit): Map<Entry, Set<Entry>> {
        val matches = HashMap<Entry, MutableSet<Entry>>()
        fun match(a: Entry, b: Entry) {
            matches.getOrPut(a) { HashSet() }.add(b)
            matches.getOrPut(b) { HashSet() }.add(a)
        }
        val (moving, still) = entries.partition { it.moves }
        val movingShare = moving.size.toFloat() / entries.size.coerceAtLeast(1)
        for (type in moving.groupBy { it.item.isGif }.values) {
            pairsWithin(type, MAX_DURATION_DIFFERENCE.toDouble(), { it.print.durationMs.toDouble() }) { a, b ->
                if (sameShape(a, b) && sameMoments(a.print, b.print)) match(a, b)
            }
        }
        // The average brightness can't differ by more than the average difference does.
        onProgress(movingShare)
        pairsWithin(still.filter { it.print.frames[0].contrast >= MIN_CONTRAST }, MAX_MEAN, { it.print.frames[0].mean }, { onProgress(movingShare + (1 - movingShare) * it) }) { a, b ->
            if (sameShape(a, b) && sameLook(a.print.frames[0], b.print.frames[0])) match(a, b)
        }
        return matches
    }

    /**
     * Splits candidates into groups after a closer look, which tells apart shots with only small changes. Every version is
     * compared with the best one, so differences can't add up along a chain; if it fits several, the closest one wins.
     */
    private suspend fun split(context: Context, store: FingerprintStore, set: Set<Entry>): List<List<Entry>> {
        val cache = HashMap<Entry, ShortArray?>()
        fun fine(e: Entry) = cache.getOrPut(e) {
            runCatching { store.loadFine(e.item) }.getOrNull()
                ?: readFine(context, e.item.uri)?.also { runCatching { store.saveFine(e.item, it) } }
        }
        /** How different they are, or null if they aren't the same picture. */
        fun difference(a: Entry, b: Entry): Double? {
            if (!sameShape(a, b)) return null
            if (a.moves) return if (a.item.isGif == b.item.isGif && sameMoments(a.print, b.print)) 0.0 else null
            if (!sameLook(a.print.frames[0], b.print.frames[0])) return null
            val side = min(a.print.shortSide, b.print.shortSide)
            if (side < 256) return 0.0 // too small for a closer look
            val fa = fine(a) ?: return null
            val fb = fine(b) ?: return null
            return if (side >= 512) compare(fa, fb, FINE, 0.08, 0.50) else compare(halve(fa), halve(fb), FINE / 2, 0.07, 0.35)
        }
        val found = ArrayList<MutableList<Entry>>()
        for (e in set.sortedWith(BEST_FIRST)) {
            coroutineContext.ensureActive()
            val group = found.mapNotNull { g -> difference(g[0], e)?.let { g to it } }.minByOrNull { it.second }?.first
            if (group != null) group += e else found += mutableListOf(e)
        }
        return found.filter { it.size > 1 }
    }

    private suspend fun <T, R> parallel(list: Collection<T>, atOnce: Int, f: suspend (T) -> R): List<R> = coroutineScope {
        val slots = Semaphore(atOnce)
        list.map { async { slots.withPermit { f(it) } } }.awaitAll()
    }

    private fun sameLength(videos: List<LibraryItem>): List<LibraryItem> {
        val sorted = videos.sortedBy { it.durationMs }
        fun close(i: Int) = i in 1..sorted.lastIndex && sorted[i].durationMs - sorted[i - 1].durationMs <= MAX_DURATION_DIFFERENCE
        return sorted.filterIndexed { i, _ -> close(i) || close(i + 1) }
    }

    /** Calls [f] for each pair of [entries] whose [value]s are at most [range] apart. */
    private suspend fun pairsWithin(
        entries: List<Entry>,
        range: Double,
        value: (Entry) -> Double,
        onProgress: (Float) -> Unit = {},
        f: (Entry, Entry) -> Unit,
    ) {
        val sorted = entries.sortedBy(value)
        for (i in sorted.indices) {
            coroutineContext.ensureActive()
            if (i % 64 == 0) onProgress(i.toFloat() / sorted.size)
            val limit = value(sorted[i]) + range
            var j = i + 1
            while (j < sorted.size && value(sorted[j]) <= limit) f(sorted[i], sorted[j++])
        }
    }

    private fun connected(matches: Map<Entry, Set<Entry>>): List<Set<Entry>> {
        val seen = HashSet<Entry>()
        return matches.keys.filter { it !in seen }.mapNotNull { start ->
            if (!seen.add(start)) return@mapNotNull null
            val queue = arrayListOf(start)
            var i = 0
            while (i < queue.size) matches.getValue(queue[i++]).filterTo(queue) { seen.add(it) }
            queue.toSet()
        }
    }

    private fun sameShape(a: Entry, b: Entry): Boolean =
        abs(ln(a.print.width.toDouble() / a.print.height) - ln(b.print.width.toDouble() / b.print.height)) < 0.02

    private fun sameLook(a: Fingerprint.Frame, b: Fingerprint.Frame): Boolean {
        if (!closeLuma(a, b, MAX_MEAN)) return false
        val color = a.chroma.indices.sumOf { abs(a.chroma[it] - b.chroma[it]) } / Fingerprint.UNIT / a.chroma.size
        return color <= MAX_COLOR && compare(a.luma, b.luma, Fingerprint.GRID, 0.05, 0.22) != null
    }

    /** Whether the brightness differs by at most [average] per cell. */
    private fun closeLuma(a: Fingerprint.Frame, b: Fingerprint.Frame, average: Double): Boolean {
        val n = a.luma.size
        val limit = (average * Fingerprint.UNIT * n).toInt()
        var sum = 0
        var i = 0
        // In steps across the whole picture (37 and 1024 share no factor), so different ones are dropped after a few cells.
        repeat(n) {
            sum += abs(a.luma[i] - b.luma[i])
            if (sum > limit) return false
            i = (i + 37) % n
        }
        return true
    }

    /**
     * Compares cell by cell, relative to the contrast around each cell: next to a sharp edge a difference means less.
     * [average] limits all cells together, [spot] the fourth most different one. Returns the average, or null if over a limit.
     */
    private fun compare(a: ShortArray, b: ShortArray, n: Int, average: Double, spot: Double): Double? {
        fun contrast(g: ShortArray, x: Int, y: Int): Int {
            var lo = Int.MAX_VALUE
            var hi = Int.MIN_VALUE
            for (v in max(0, y - 1)..min(n - 1, y + 1)) for (u in max(0, x - 1)..min(n - 1, x + 1)) {
                val c = g[v * n + u].toInt()
                if (c < lo) lo = c
                if (c > hi) hi = c
            }
            return hi - lo
        }
        var sum = 0.0
        var over = 0
        for (y in 0 until n) for (x in 0 until n) {
            val d = abs(a[y * n + x] - b[y * n + x]) / (10 * Fingerprint.UNIT + min(contrast(a, x, y), contrast(b, x, y)))
            sum += d
            if (d > spot && ++over >= 4) return null
        }
        return (sum / (n * n)).takeIf { it <= average }
    }

    private fun halve(g: ShortArray): ShortArray {
        val n = FINE / 2
        return ShortArray(n * n) {
            val i = it / n * 2 * FINE + it % n * 2
            ((g[i] + g[i + 1] + g[i + FINE] + g[i + FINE + 1]) / 4).toShort()
        }
    }

    private fun sameMoments(a: Fingerprint, b: Fingerprint): Boolean {
        val pairs = a.frames.zip(b.frames).filter { (p, q) -> p.contrast >= MIN_CONTRAST && q.contrast >= MIN_CONTRAST }
        return pairs.size >= 2 && pairs.all { (p, q) -> correlation(p, q) >= MIN_CORRELATION }
    }

    /** How alike they are, ignoring the overall brightness (it can change when a video is converted). */
    private fun correlation(p: Fingerprint.Frame, q: Fingerprint.Frame): Double {
        val product = p.luma.indices.sumOf { (p.luma[it] / Fingerprint.UNIT - p.mean) * (q.luma[it] / Fingerprint.UNIT - q.mean) } / p.luma.size
        return product / (p.contrast * q.contrast)
    }

    /** With [rough], only a quick look where there is one: a photo's stored preview, or a single moment of a video. */
    private fun read(context: Context, item: LibraryItem, rough: Boolean): Fingerprint? = attempt {
        when {
            item.durationMs > 0 -> readVideo(context, item, rough)
            item.isGif -> readGif(context, item.uri)
            else -> {
                val small = ImageCompressor.decodeSmall(context, item.uri, 256, preview = rough)
                if (min(small.bitmap.width, small.bitmap.height) < 64) null // too small to tell
                else Fingerprint(small.size.width, small.size.height, 0, listOf(Fingerprint.frame(small.bitmap)), small.isPreview).also { small.bitmap.recycle() }
            }
        }
    }

    private fun readFine(context: Context, uri: Uri): ShortArray? = attempt {
        val bitmap = ImageCompressor.decodeSmall(context, uri, 512).bitmap
        Fingerprint.fine(bitmap, FINE).also { bitmap.recycle() }
    }

    /** null for files that can't be read; those are never called similar. */
    private fun <T> attempt(f: () -> T?): T? = try {
        f()
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun readVideo(context: Context, item: LibraryItem, rough: Boolean): Fingerprint? {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, item.uri)
            fun number(key: Int) = mmr.extractMetadata(key)?.toIntOrNull() ?: 0
            val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (w <= 0 || h <= 0) return null
            val sideways = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
            val frames = (if (rough) listOf(MOMENTS[1]) else MOMENTS).map { m ->
                val at = (item.durationMs * 1000 * m).toLong()
                val bitmap = mmr.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST, 320, 320) ?: return null
                if (min(bitmap.width, bitmap.height) < Fingerprint.GRID) return null
                Fingerprint.frame(bitmap).also { bitmap.recycle() }
            }
            return Fingerprint(if (sideways) h else w, if (sideways) w else h, item.durationMs, frames, rough)
        } finally {
            mmr.release()
        }
    }

    private fun readGif(context: Context, uri: Uri): Fingerprint? {
        val decoder = GifCodec.decoder(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        if (min(decoder.width, decoder.height) < 64) return null
        val duration = (0 until decoder.frameCount).sumOf { decoder.getDelay(it).toLong() }
        val frames = ArrayList<Fingerprint.Frame>()
        var end = 0L
        for (i in 0 until decoder.frameCount) {
            // Each frame is drawn on top of the one before, so all of them up to the last moment are decoded.
            decoder.advance()
            val bitmap = decoder.nextFrame ?: return null
            end += decoder.getDelay(i)
            if (end > duration * MOMENTS[frames.size]) {
                val frame = Fingerprint.frame(bitmap)
                while (frames.size < MOMENTS.size && end > duration * MOMENTS[frames.size]) frames += frame
            }
            bitmap.recycle()
            if (frames.size == MOMENTS.size) return Fingerprint(decoder.width, decoder.height, duration, frames)
        }
        return null
    }
}

/**
 * Where scan results are kept: with the app's own data, which Android doesn't clear by itself. They used to be in the
 * cache, which Android and phone cleaners empty whenever they like (first for apps with a big cache), so they are
 * moved from there, whole, the first time.
 */
internal fun scanDatabase(context: Context, name: String): File {
    val file = File(context.noBackupFilesDir, name)
    val parts = listOf("", "-wal", "-shm", "-journal").map { File(context.cacheDir, name + it) }.filter { it.exists() }
    if (parts.isEmpty()) return file
    // Copied rather than moved: a moved file would keep the mark that makes Android count it as cache.
    val copied = file.exists() || runCatching {
        for (old in parts) {
            val tmp = File(context.noBackupFilesDir, old.name + ".tmp")
            old.copyTo(tmp, overwrite = true)
            check(tmp.renameTo(File(context.noBackupFilesDir, old.name)))
        }
    }.isSuccess
    if (copied) parts.forEach { it.delete() }
    return File(context.noBackupFilesDir, name).takeIf { copied } ?: File(context.cacheDir, name)
}

/** Every file of the saved scan results, where they are now and where earlier versions kept them. */
internal fun scanDataFiles(context: Context): List<File> =
    listOf("fingerprints.db", "lockscreen.db").flatMap { name ->
        listOf(context.noBackupFilesDir, context.cacheDir).flatMap { dir -> listOf("", "-wal", "-shm", "-journal").map { File(dir, name + it) } }
    }.filter { it.exists() }

/**
 * Remembers fingerprints between launches, so only new files have to be opened. Failing to read or save one is fine:
 * it is made again.
 */
private class FingerprintStore(context: Context) :
    SQLiteOpenHelper(context, scanDatabase(context, "fingerprints.db").path, null, 5) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE prints (id INTEGER PRIMARY KEY, size INTEGER, modified INTEGER, print BLOB NOT NULL, fine BLOB, rough INTEGER NOT NULL DEFAULT 0)")

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion in 3..4) {
            if (oldVersion == 3) db.execSQL("ALTER TABLE prints ADD COLUMN fine BLOB")
            db.execSQL("ALTER TABLE prints ADD COLUMN rough INTEGER NOT NULL DEFAULT 0")
        } else {
            db.execSQL("DROP TABLE prints")
            onCreate(db)
        }
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onUpgrade(db, oldVersion, newVersion)

    fun load(): Map<Key, Fingerprint> = readableDatabase.rawQuery("SELECT id, size, modified, print, rough FROM prints", null).use { c ->
        buildMap { while (c.moveToNext()) put(Key(c.getLong(0), c.getLong(1), c.getLong(2)), Fingerprint.fromBytes(c.getBlob(3), c.getInt(4) != 0)) }
    }

    fun save(item: LibraryItem, print: Fingerprint) {
        val key = key(item)
        val row = ContentValues().apply {
            put("id", key.id)
            put("size", key.size)
            put("modified", key.modifiedSec)
            put("print", print.toBytes())
            put("rough", print.rough)
        }
        writableDatabase.insertWithOnConflict("prints", null, row, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun loadFine(item: LibraryItem): ShortArray? {
        val blob = readableDatabase.rawQuery("SELECT fine FROM prints WHERE id = ?", arrayOf(key(item).id.toString())).use { c ->
            if (!c.moveToFirst() || c.isNull(0)) null else c.getBlob(0)
        } ?: return null
        // Saved uncompressed by earlier versions: those start with a small brightness value, never the zip header.
        val compressed = blob[0] == ZIP_HEADER
        val bytes = if (compressed) inflate(blob) else blob
        val fine = ByteBuffer.wrap(bytes).let { b -> ShortArray(b.capacity() / 2) { b.getShort() } }
        if (!compressed) runCatching { saveFine(item, fine) }
        return fine
    }

    /** Zipped: the same values come back, in about half the space or less (smooth pictures shrink most). */
    fun saveFine(item: LibraryItem, fine: ShortArray) {
        val bytes = ByteBuffer.allocate(fine.size * 2).apply { for (v in fine) putShort(v) }.array()
        writableDatabase.update("prints", ContentValues().apply { put("fine", deflate(bytes)) }, "id = ?", arrayOf(key(item).id.toString()))
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream(bytes.size / 2)
            val buf = ByteArray(8192)
            while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(bytes: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream(bytes.size * 3)
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) error("Damaged fingerprint")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /** Forgets files that were deleted or changed. */
    fun keepOnly(items: List<LibraryItem>) {
        if (items.isEmpty()) return // the library couldn't be read, rather than every file being gone
        val keys = items.mapTo(HashSet(), ::key)
        val gone = readableDatabase.rawQuery("SELECT id, size, modified FROM prints", null).use { c ->
            buildList { while (c.moveToNext()) Key(c.getLong(0), c.getLong(1), c.getLong(2)).let { if (it !in keys) add(it.id) } }
        }
        for (id in gone) writableDatabase.delete("prints", "id = ?", arrayOf(id.toString()))
        shrink()
    }

    /** The file doesn't get smaller when rows are deleted or made smaller, until it is rebuilt; worth it once a lot is unused. */
    private fun shrink() {
        fun number(pragma: String) = readableDatabase.rawQuery("PRAGMA $pragma", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        val free = number("freelist_count")
        if (free * 4 > number("page_count") && free * number("page_size") > 16_000_000) writableDatabase.execSQL("VACUUM")
    }

    /** Photos and videos are numbered together, so the number alone tells which file it is; the rest whether it has changed. */
    data class Key(val id: Long, val size: Long, val modifiedSec: Long)

    companion object {
        /** The first byte of zipped data (zlib, default settings). */
        private const val ZIP_HEADER = 0x78.toByte()

        fun key(item: LibraryItem) = Key(ContentUris.parseId(item.uri), item.size, item.modifiedSec)
    }
}
