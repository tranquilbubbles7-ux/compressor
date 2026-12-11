package app.compressor

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Files with exactly the same contents, oldest first; or if [similar], versions of the same picture or video, best first. */
data class DuplicateGroup(val id: String, val copies: List<LibraryItem>, val similar: Boolean = false) {
    /** Space used by all copies but the first. */
    val extraBytes: Long get() = copies.drop(1).sumOf { it.size }
}

enum class DuplicatesTab(val label: String) { EXACT("Exact copies"), SIMILAR("Similar") }

/** Finds byte-for-byte identical photos and videos. Only files that share their exact size are ever read. */
object DuplicateFinder {
    private const val QUICK_BYTES = 64 * 1024

    // Copies of a camera photo all have the date it was taken, so those are ordered by when each copy was saved.
    internal val OLDEST_FIRST = compareBy<LibraryItem>({ it.date }, { it.modifiedSec }, { ContentUris.parseId(it.uri) })

    // Hashes of files already read since the app started, so scanning again is quick.
    private val cache = ConcurrentHashMap<String, String>()

    suspend fun find(context: Context, items: List<LibraryItem>, onProgress: (Float) -> Unit): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val sameSize = items.groupBy { it.size }.values.filter { it.size > 1 }
        // The first 64 KB already tells most same-sized files apart; only the rest are read completely.
        val sameStart = split(context, sameSize, full = false) {}
        val total = sameStart.sumOf { g -> g.sumOf { it.size } }.coerceAtLeast(1)
        val done = AtomicLong()
        split(context, sameStart, full = true) { onProgress((done.addAndGet(it).toFloat() / total).coerceAtMost(1f)) }
            .map { g -> DuplicateGroup(cache.getValue(key(g.first(), true)), g.sortedWith(OLDEST_FIRST)) }
            .sortedByDescending { it.extraBytes }
    }

    private suspend fun split(
        context: Context,
        groups: List<List<LibraryItem>>,
        full: Boolean,
        onRead: (Long) -> Unit,
    ): List<List<LibraryItem>> = coroutineScope {
        val slots = Semaphore(4)
        groups.map { group ->
            async {
                group.map { item -> async { slots.withPermit { item to hash(context, item, full, onRead) } } }.awaitAll()
                    .filter { it.second != null } // unreadable files are never called duplicates
                    .groupBy({ it.second }, { it.first }).values.filter { it.size > 1 }
            }
        }.awaitAll().flatten()
    }

    private fun key(item: LibraryItem, full: Boolean) = "${item.uri}|${item.size}|${item.modifiedSec}|$full"

    private suspend fun hash(context: Context, item: LibraryItem, full: Boolean, onRead: (Long) -> Unit): String? {
        cache[key(item, full)]?.let { onRead(item.size); return it }
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(if (full) 256 * 1024 else QUICK_BYTES)
            var read = 0L
            Originals.openUnredacted(context, item.uri).use { input ->
                while (full || read < QUICK_BYTES) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf, 0, if (full) buf.size else (QUICK_BYTES - read).toInt())
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    read += n
                    onRead(n.toLong())
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }.also { cache[key(item, full)] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

class DuplicatesViewModel(app: Application) : AndroidViewModel(app) {
    /** Every photo and video on the phone, newest first (the order galleries show them in). */
    var library by mutableStateOf<List<LibraryItem>>(emptyList())
        private set
    var tab by mutableStateOf(DuplicatesTab.EXACT)
        private set
    private var exact by mutableStateOf<List<DuplicateGroup>?>(null)
    private var similar by mutableStateOf<List<DuplicateGroup>?>(null)
    /** The open tab's groups; null until they were first looked for. */
    val groups: List<DuplicateGroup>? get() = groupsIn(tab)
    fun groupsIn(tab: DuplicatesTab): List<DuplicateGroup>? = if (tab == DuplicatesTab.EXACT) exact else shownSimilar

    /** What is being looked for now. Similar files come after exact copies, which needn't wait for them. */
    private var searching by mutableStateOf<DuplicatesTab?>(null)
    /** Whether the open tab is still being filled. */
    val scanning: Boolean get() = searching == DuplicatesTab.EXACT || (searching != null && searching == tab)
    /** Whether the similar files are from before the latest scan. */
    private var similarOutdated = true
    /** Whether the latest scan got through the exact copies, so that only similar files are left to look for. */
    private var exactDone = false
    /** Which files are exactly the same, from the latest scan. */
    private var content: Map<Uri, String> = emptyMap()

    /** How far the current search is. */
    private var searched by mutableStateOf(0f)
    /** Whether the search for similar files comes after one for exact copies, which then fills the start of its bar. */
    private var afterExact = false
    /** How far the search is; looking for similar files goes on while the other tab is open. Full once it is done. */
    val progress: Float get() = when {
        searching == null -> 1f
        searching == DuplicatesTab.EXACT -> if (tab == DuplicatesTab.EXACT) searched else EXACT_SHARE * searched
        afterExact -> EXACT_SHARE + (1 - EXACT_SHARE) * searched
        else -> searched
    }
    /** False only before the first search. */
    val hasProgress: Boolean get() = searching != null || exact != null
    var message by mutableStateOf<String?>(null)

    private val marks = DuplicatesTab.entries.associateWith { mutableStateListOf<Uri>() }
    /** The open tab's files ticked for deletion. Nothing is ever ticked automatically: copies may be saved twice on purpose. */
    val marked: SnapshotStateList<Uri> get() = markedIn(tab)
    fun markedIn(tab: DuplicatesTab): SnapshotStateList<Uri> = marks.getValue(tab)

    /** The last files moved to the trash, for Undo. */
    var lastTrashed by mutableStateOf<List<Uri>>(emptyList())

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Full paths of folders whose files are left out (not their subfolders). Kept when the app closes. */
    var ignored by mutableStateOf(prefs.getStringSet(IGNORED, null).orEmpty().toSet())
        private set

    /** Similar files the user doesn't want listed, as the files of each group. Kept when the app closes. */
    private var dismissed by mutableStateOf(prefs.getStringSet(DISMISSED, null).orEmpty().mapTo(HashSet()) { it.split(' ').toSet() } as Set<Set<String>>)
    // A group comes back once it has a version that wasn't there when it was dismissed.
    private val shownSimilar by derivedStateOf { similar?.filter { g -> dismissed.none { it.containsAll(files(g)) } } }
    /** How many groups aren't listed because they were dismissed. */
    val dismissedCount: Int get() = similar.orEmpty().size - shownSimilar.orEmpty().size
    /** The last group dismissed, for Undo. */
    var lastDismissed by mutableStateOf<DuplicateGroup?>(null)

    private fun files(group: DuplicateGroup): Set<String> = group.copies.mapTo(HashSet()) { it.uri.toString() }

    fun dismiss(group: DuplicateGroup) {
        saveDismissed(dismissed + setOf(files(group)))
        val gone = group.copies.map { it.uri }.toSet()
        markedIn(DuplicatesTab.SIMILAR).removeAll { it in gone }
        lastDismissed = group
    }

    fun undoDismiss(group: DuplicateGroup) = saveDismissed(dismissed - setOf(files(group)))

    fun showDismissed() = saveDismissed(emptySet())

    private fun saveDismissed(groups: Set<Set<String>>) {
        dismissed = groups
        prefs.edit().putStringSet(DISMISSED, groups.mapTo(HashSet()) { it.joinToString(" ") }).apply()
    }

    fun ignore(dir: String) {
        saveIgnored(ignored + dir)
        refresh(sort = true)
    }

    fun unignore(dir: String) {
        saveIgnored(ignored - dir)
        scan() // its files were not compared; the others' hashes are remembered
    }

    private fun saveIgnored(dirs: Set<String>) {
        ignored = dirs
        prefs.edit().putStringSet(IGNORED, dirs).apply()
    }

    /** Drops deleted files and ignored folders from the groups, then groups of one, and ticks that no longer apply. */
    private fun refresh(sort: Boolean) {
        val present = library.filter { it.dir !in ignored }.mapTo(HashSet()) { it.uri }
        fun clean(groups: List<DuplicateGroup>) = groups.map { g -> g.copy(copies = g.copies.filter { it.uri in present }) }
            // Versions that are all exactly the same belong in the other tab only.
            .filter { g -> g.copies.size > 1 && (!g.similar || g.copies.distinctBy { content[it.uri] ?: it.uri }.size > 1) }
            .let { if (sort) it.sortedByDescending { g -> g.extraBytes } else it }
        exact = exact?.let(::clean)
        similar = similar?.let(::clean)
        for ((tab, groups) in listOf(DuplicatesTab.EXACT to exact, DuplicatesTab.SIMILAR to similar)) {
            val still = groups.orEmpty().flatMap { g -> g.copies.map { it.uri } }.toSet()
            marks.getValue(tab).retainAll { it in still }
        }
    }

    private var job: Job? = null

    fun open(tab: DuplicatesTab) {
        this.tab = tab
        // Similar files are only looked for when asked for: the first time, every photo has to be opened.
        if (tab == DuplicatesTab.SIMILAR && similarOutdated && searching == null) search(exactToo = !exactDone)
    }

    fun scan() = search(exactToo = true)

    private fun search(exactToo: Boolean) {
        job?.cancel()
        job = viewModelScope.launch {
            searching = if (exactToo) DuplicatesTab.EXACT else DuplicatesTab.SIMILAR
            afterExact = exactToo
            similarOutdated = true
            searched = 0f
            try {
                val ctx = getApplication<Application>()
                if (exactToo) {
                    exactDone = false
                    library = withContext(Dispatchers.IO) { MediaLibrary.loadAll(ctx) }
                    val found = DuplicateFinder.find(ctx, library.filter { it.dir !in ignored }) { searched = it }
                    content = found.flatMap { g -> g.copies.map { it.uri to g.id } }.toMap()
                    exact = found
                    exactDone = true
                    refresh(sort = true)
                }
                if (tab == DuplicatesTab.SIMILAR) {
                    searching = DuplicatesTab.SIMILAR
                    searched = 0f
                    similar = SimilarFinder.find(ctx, library.filter { it.dir !in ignored }, content) { if (it > searched) searched = it } // several files are read at once
                    similarOutdated = false
                    refresh(sort = true) // files may have been deleted meanwhile
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Couldn't scan: ${e.message ?: e.javaClass.simpleName}"
                if (exact == null) exact = emptyList()
                if (tab == DuplicatesTab.SIMILAR && similar == null) similar = emptyList()
            } finally {
                if (coroutineContext[Job] == job) searching = null
            }
        }
    }

    private val groupByUri by derivedStateOf { groups.orEmpty().flatMap { g -> g.copies.map { it.uri to g } }.toMap() }

    fun groupOf(uri: Uri): DuplicateGroup? = groupByUri[uri]

    /** Ticks or unticks a copy. Ticking every copy of a file is allowed; deleting then asks first. */
    fun toggle(item: LibraryItem) {
        if (!marked.remove(item.uri) && groupOf(item.uri) != null) marked.add(item.uri)
    }

    /** The files of which no copy would be left after deleting [uris]. */
    fun wipedBy(uris: List<Uri>): List<DuplicateGroup> {
        val gone = uris.toSet()
        return groups.orEmpty().filter { g -> g.copies.all { it.uri in gone } }
    }

    /** [before] plus the files of [range] that may be ticked: those with duplicates. */
    fun withRange(before: List<Uri>, range: List<Uri>): List<Uri> {
        val result = LinkedHashSet(before)
        range.filterTo(result) { groupOf(it) != null }
        return result.toList()
    }

    val markedBytes: Long get() = groups.orEmpty().sumOf { g -> g.copies.sumOf { if (it.uri in marked) it.size else 0L } }

    /**
     * The ticked copies that are safe to delete right now (files may have been deleted or changed in another app since
     * the scan): unless all copies were ticked, an unticked one must still be on the phone.
     */
    suspend fun checkedForDeletion(): List<Uri> = withContext(Dispatchers.IO) {
        groups.orEmpty().flatMap { g ->
            val (remove, keep) = g.copies.partition { it.uri in marked }
            if (remove.isNotEmpty() && (keep.isEmpty() || keep.any { isUnchanged(it) })) remove.filter { isUnchanged(it) }.map { it.uri } else emptyList()
        }
    }

    private fun isUnchanged(item: LibraryItem): Boolean = try {
        getApplication<Application>().contentResolver.query(
            item.uri, arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED), null, null, null,
        )?.use { it.moveToFirst() && it.getLong(0) == item.size && it.getLong(1) == item.modifiedSec } ?: false
    } catch (_: Exception) {
        false
    }

    fun onTrashed(uris: List<Uri>) {
        val gone = uris.toSet()
        library = library.filter { it.uri !in gone }
        refresh(sort = false) // the list stays where it is
        lastTrashed = uris
    }

    private companion object {
        const val IGNORED = "ignored_folders"
        const val DISMISSED = "dismissed_similar"
        /** The part of the bar for exact copies when similar files are looked for too, which takes much longer. */
        const val EXACT_SHARE = 0.1f
    }
}
