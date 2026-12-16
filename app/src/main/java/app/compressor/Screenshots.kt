package app.compressor

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/**
 * Finds screenshots taken of the same screen over and over, such as the ones some phones take of their lock screen by
 * themselves. Those all look alike apart from a small part (the clock, the date, a notification), which screenshots of
 * different things don't: what they have in common is at most a background, and the rest of the screen differs.
 */
object RepeatedScreenshots {
    /** Fewer are left alone: a few screenshots of the same app screen are usually taken on purpose. */
    const val MIN_GROUP = 5

    /** Share of the screen that may differ: the clock and date, a notification or two. */
    private const val MAX_CHANGED = 0.3

    /** How much a cell's brightness and color may change and still count as the same, in 0-255 steps. */
    private val LUMA_STEP = (12 * Fingerprint.UNIT).toInt()
    private val COLOR_STEP = (6 * Fingerprint.UNIT).toInt()

    /** How many of a group's latest screenshots a new one is compared with, as notifications come and go. */
    private const val RECENT = 3

    /** Cells looked at before a screenshot that is clearly different is passed over. */
    private const val SAMPLE = 64

    /** Pictures the phone saved as screenshots, by their name or folder. */
    fun isScreenshot(item: LibraryItem): Boolean =
        item.durationMs == 0L && !item.isGif &&
            ("screenshot" in item.name.lowercase() || "screenshot" in item.folderName.lowercase() || "/screenshots" in item.dir.lowercase())

    /** Groups of at least [MIN_GROUP] screenshots of the same screen, the largest first, each newest first. */
    suspend fun find(context: Context, items: List<LibraryItem>, onProgress: (Float) -> Unit): List<DuplicateGroup> {
        val shots = items.filter(::isScreenshot)
        val prints = SimilarFinder.stills(context, shots) { onProgress(0.95f * it) }
        return withContext(Dispatchers.Default) {
            group(prints).filter { it.items.size >= MIN_GROUP }.map { g ->
                val copies = g.items.map { it.copy(width = g.width, height = g.height) }.sortedByDescending { it.date }
                DuplicateGroup("repeated ${copies.last().uri}", copies, repeated = true)
            }.sortedByDescending { it.copies.size }
        }.also { onProgress(1f) }
    }

    private class Group(val width: Int, val height: Int) {
        val items = ArrayList<LibraryItem>()
        val recent = ArrayDeque<Fingerprint.Frame>()
    }

    /**
     * Goes through the screenshots oldest first. Each joins the first group it looks like, compared with the group's
     * latest screenshots, so a clock that shows a different time every day doesn't matter. Groups added to lately are
     * tried first: the same screen tends to come back.
     */
    private suspend fun group(prints: List<Pair<LibraryItem, Fingerprint>>): List<Group> {
        val groups = ArrayList<Group>()
        for ((item, print) in prints.sortedBy { it.first.date }) {
            coroutineContext.ensureActive()
            val frame = print.frames[0]
            val i = groups.indexOfFirst { g -> g.width == print.width && g.height == print.height && g.recent.any { alike(it, frame) } }
            val g = if (i >= 0) groups.removeAt(i) else Group(print.width, print.height)
            g.items += item
            g.recent.addLast(frame)
            if (g.recent.size > RECENT) g.recent.removeFirst()
            groups.add(0, g)
        }
        return groups
    }

    private fun alike(a: Fingerprint.Frame, b: Fingerprint.Frame): Boolean =
        mostlySame(a.luma, b.luma, LUMA_STEP) && mostlySame(a.chroma, b.chroma, COLOR_STEP)

    /** Whether at most [MAX_CHANGED] of the cells differ by more than [step]. */
    private fun mostlySame(a: ShortArray, b: ShortArray, step: Int): Boolean {
        val n = a.size
        val limit = (n * MAX_CHANGED).toInt()
        var changed = 0
        var i = 0
        // In steps across the whole picture (37 shares no factor with the number of cells), so the first cells looked at
        // are spread over all of it: if half of those differ, the screenshots aren't of the same screen.
        for (k in 1..n) {
            if (abs(a[i] - b[i]) > step && ++changed > limit) return false
            if (k == SAMPLE && changed > SAMPLE / 2) return false
            i = (i + 37) % n
        }
        return true
    }
}
