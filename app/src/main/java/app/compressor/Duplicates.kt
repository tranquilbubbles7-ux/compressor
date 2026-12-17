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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Files with exactly the same contents, oldest first; or if [similar], versions of the same picture or video, best first;
 * or if [repeated], screenshots of the same screen taken again and again, newest first.
 */
data class DuplicateGroup(val id: String, val copies: List<LibraryItem>, val similar: Boolean = false, val repeated: Boolean = false) {
    /** Space used by all copies but the first; for repeated screenshots by all of them, as none is the one to keep. */
    val extraBytes: Long get() = (if (repeated) copies else copies.drop(1)).sumOf { it.size }
}

enum class DuplicatesTab(val label: String) { EXACT("Exact copies"), SIMILAR("Similar"), SCREENSHOTS("Lock screen") }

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
            // Without the GPS data, which Android blanks the same way in every file, so copies still match. Reading it
            // would count as using the location.
            (context.contentResolver.openInputStream(item.uri) ?: return null).use { input ->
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
    private var tabState by mutableStateOf(DuplicatesTab.EXACT)
    /** The open tab; how full the bar is depends on it, so the notification hears of it too. */
    var tab: DuplicatesTab
        get() = tabState
        private set(v) { tabState = v; report() }
    private var exact by mutableStateOf<List<DuplicateGroup>?>(null)
    private var similar by mutableStateOf<List<DuplicateGroup>?>(null)
    private var repeated by mutableStateOf<List<DuplicateGroup>?>(null)
    /** The open tab's groups; null until they were first looked for. */
    val groups: List<DuplicateGroup>? get() = groupsIn(tab)
    fun groupsIn(tab: DuplicatesTab): List<DuplicateGroup>? = if (tab == DuplicatesTab.EXACT) exact else shown.getValue(tab).value

    /** What is being looked for now. Similar files and repeated screenshots come after exact copies, which needn't wait for them. */
    private var searchingState by mutableStateOf<DuplicatesTab?>(null)
    private var searching: DuplicatesTab?
        get() = searchingState
        set(v) { searchingState = v; report() }
    /** What is being looked for now, if anything. */
    val searchingFor: DuplicatesTab? get() = searching
    /** Whether the open tab is still being filled. */
    val scanning: Boolean get() = searching == DuplicatesTab.EXACT || (searching != null && searching == tab)
    /** The tabs after the first whose groups are from before the latest scan. */
    private val outdated = LATER.toMutableSet()
    /** Whether the latest scan got through the exact copies, so that only the open tab's files are left to look for. */
    private var exactDone = false
    /** Tells whether any file was saved, changed or deleted since the latest scan. */
    private var scanned = 0L
    private fun signature(items: List<LibraryItem>): Long =
        items.fold(items.size.toLong()) { h, it -> h + (it.uri.hashCode() * 31L + it.size) * 31L + it.modifiedSec }

    /** Which files are exactly the same, from the latest scan. */
    private var content: Map<Uri, String> = emptyMap()

    /** How far the current search is. */
    private var searchedState by mutableStateOf(0f)
    private var searched: Float
        get() = searchedState
        set(v) { searchedState = v; report() }

    /** Tells the notification shown while searching in the background how far the search is; also ends it. */
    private fun report() { ScanStatus.state.value = searching?.let { ScanStatus.State(it, progress) } }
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

    private fun dismissKey(tab: DuplicatesTab) = if (tab == DuplicatesTab.SIMILAR) DISMISSED else DISMISSED_REPEATED

    /** Similar files and repeated screenshots the user doesn't want listed, as the files of each group. Kept when the app closes. */
    private val dismissed = LATER.associateWith { t ->
        @Suppress("UNCHECKED_CAST")
        mutableStateOf(prefs.getStringSet(dismissKey(t), null).orEmpty().mapTo(HashSet()) { it.split(' ').toSet() } as Set<Set<String>>)
    }
    private fun found(tab: DuplicatesTab) = when (tab) {
        DuplicatesTab.EXACT -> exact
        DuplicatesTab.SIMILAR -> similar
        DuplicatesTab.SCREENSHOTS -> repeated
    }
    // A group comes back once it has a file that wasn't there when it was dismissed.
    private val shown = LATER.associateWith { t ->
        derivedStateOf { found(t)?.filter { g -> dismissed.getValue(t).value.none { it.containsAll(files(g)) } } }
    }
    /** How many of the open tab's groups aren't listed because they were dismissed. */
    val dismissedCount: Int get() = if (tab == DuplicatesTab.EXACT) 0 else found(tab).orEmpty().size - groupsIn(tab).orEmpty().size
    /** The last group dismissed, for Undo. */
    var lastDismissed by mutableStateOf<DuplicateGroup?>(null)

    private fun files(group: DuplicateGroup): Set<String> = group.copies.mapTo(HashSet()) { it.uri.toString() }

    private fun tabOf(group: DuplicateGroup) = when {
        group.repeated -> DuplicatesTab.SCREENSHOTS
        group.similar -> DuplicatesTab.SIMILAR
        else -> DuplicatesTab.EXACT
    }

    fun dismiss(group: DuplicateGroup) {
        val t = tabOf(group)
        saveDismissed(t, dismissed.getValue(t).value + setOf(files(group)))
        val gone = group.copies.map { it.uri }.toSet()
        markedIn(t).removeAll { it in gone }
        lastDismissed = group
    }

    fun undoDismiss(group: DuplicateGroup) = tabOf(group).let { t -> saveDismissed(t, dismissed.getValue(t).value - setOf(files(group))) }

    fun showDismissed() { if (tab != DuplicatesTab.EXACT) saveDismissed(tab, emptySet()) }

    private fun saveDismissed(tab: DuplicatesTab, groups: Set<Set<String>>) {
        dismissed.getValue(tab).value = groups
        prefs.edit().putStringSet(dismissKey(tab), groups.mapTo(HashSet()) { it.joinToString(" ") }).apply()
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
            // Versions that are all exactly the same belong in the first tab only.
            .filter { g -> g.copies.size >= (if (g.repeated) RepeatedScreenshots.MIN_GROUP else 2) && (!g.similar || g.copies.distinctBy { content[it.uri] ?: it.uri }.size > 1) }
            // Repeated screenshots by how many there are: those are what a phone that takes them by itself has most of.
            .let { if (sort) it.sortedByDescending { g -> if (g.repeated) g.copies.size.toLong() else g.extraBytes } else it }
        exact = exact?.let(::clean)
        similar = similar?.let(::clean)
        repeated = repeated?.let(::clean)
        for (tab in DuplicatesTab.entries) {
            val still = found(tab).orEmpty().flatMap { g -> g.copies.map { it.uri } }.toSet()
            marks.getValue(tab).retainAll { it in still }
        }
    }

    private var job: Job? = null

    fun open(tab: DuplicatesTab) {
        this.tab = tab
        // Similar files and repeated screenshots are only looked for when asked for: the first time, every photo has to be
        // opened. A search under way is finished first, then goes on with the open tab.
        if (tab in outdated) {
            if (searching == null) search(exactToo = !exactDone)
            else ScanService.start(getApplication()) // asked for now, while the app is in front
        }
    }

    /** Space the saved scan results take; null until measured. */
    var scanDataBytes by mutableStateOf<Long?>(null)
        private set

    fun measureScanData() {
        viewModelScope.launch { scanDataBytes = withContext(Dispatchers.IO) { scanDataFiles(getApplication()).sumOf { it.length() } } }
    }

    /** Deletes the saved scan results, after stopping a search that may be writing them. The next scans start over. */
    fun clearScanData() {
        viewModelScope.launch {
            job?.cancelAndJoin()
            withContext(Dispatchers.IO) { scanDataFiles(getApplication()).forEach { it.delete() } }
            outdated += LATER
            similar = null
            repeated = null
            refresh(sort = false)
            scanDataBytes = 0
            message = "Saved scan results cleared"
        }
    }

    /** Scans everything again, even if no file changed (after unignoring a folder, or when asked to). */
    fun scan() = search(exactToo = true, force = true)

    /** Scans again if files were saved, changed or deleted since, unless a search is still under way. */
    fun scanIfIdle() { if (searching == null) search(exactToo = true, force = false) }

    /** Starts the open tab's search again after it was canceled. */
    fun resume() { if (tab == DuplicatesTab.EXACT) scan() else open(tab) }

    /** Stops the search. What is left is looked for the next time its tab is opened. */
    fun cancelSearch() { job?.cancel() }

    init {
        ScanStatus.onCancel = ::cancelSearch
    }

    /** Whether to ask once for showing notifications, so the search can show how far it is while the app is in the background. */
    fun askNotificationsOnce(): Boolean = !prefs.getBoolean(ASKED_NOTIFICATIONS, false).also { prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply() }

    /**
     * Searches for exact copies if [exactToo], then for the open tab's files, and for those of any other tab opened
     * meanwhile. Each goes on to the end with the app in the background (the view model lives as long as the app) or
     * this screen closed; a foreground service keeps Android from stopping it.
     */
    private fun search(exactToo: Boolean, force: Boolean = false) {
        job?.cancel()
        job = viewModelScope.launch {
            val finished = ArrayList<Pair<DuplicatesTab, Int>>()
            searching = if (exactToo) DuplicatesTab.EXACT else tab
            afterExact = exactToo
            searched = 0f
            try {
                val ctx = getApplication<Application>()
                val loaded = if (exactToo) withContext(Dispatchers.IO) { MediaLibrary.loadAll(ctx) } else null
                // Nothing to look for again if no file was saved, changed or deleted since the last scan.
                if (loaded != null && (force || !exactDone || signature(loaded) != scanned)) {
                    // The bar of the tabs after the first counts this search too, so the notification shows it as well.
                    if (tab != DuplicatesTab.EXACT) ScanService.start(ctx)
                    exactDone = false
                    outdated += LATER
                    library = loaded
                    scanned = signature(loaded)
                    val found = DuplicateFinder.find(ctx, library.filter { it.dir !in ignored }) { searched = it }
                    content = found.flatMap { g -> g.copies.map { it.uri to g.id } }.toMap()
                    exact = found
                    exactDone = true
                    refresh(sort = true)
                }
                // The open tab, then whichever is open once that is done, until the open one is up to date.
                while (true) {
                    val next = tab.takeIf { it in outdated } ?: break
                    // Searches that open every photo take long, so they go on with the app in the background.
                    ScanService.start(ctx)
                    searching = next
                    searched = 0f
                    val items = library.filter { it.dir !in ignored }
                    val progress = { p: Float -> if (p > searched) searched = p } // several files are read at once
                    if (next == DuplicatesTab.SIMILAR) similar = SimilarFinder.find(ctx, items, content, progress)
                    else repeated = RepeatedScreenshots.find(ctx, items, progress)
                    outdated -= next
                    refresh(sort = true) // files may have been deleted meanwhile
                    finished += next to groupsIn(next).orEmpty().size
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Couldn't scan: ${e.message ?: e.javaClass.simpleName}"
                if (exact == null) exact = emptyList()
                if (tab == DuplicatesTab.SIMILAR && similar == null) similar = emptyList()
                if (tab == DuplicatesTab.SCREENSHOTS && repeated == null) repeated = emptyList()
            } finally {
                if (coroutineContext[Job] == job) {
                    searching = null // which also ends the service
                    if (coroutineContext.isActive) ScanService.notifyDone(getApplication(), finished) // not when stopped
                }
            }
        }
    }

    private val groupByUri by derivedStateOf { groups.orEmpty().flatMap { g -> g.copies.map { it.uri to g } }.toMap() }

    fun groupOf(uri: Uri): DuplicateGroup? = groupByUri[uri]

    /** Ticks or unticks a copy. Ticking every copy of a file is allowed; deleting then asks first. */
    fun toggle(item: LibraryItem) {
        if (!marked.remove(item.uri) && groupOf(item.uri) != null) marked.add(item.uri)
    }

    /** The files of which no copy would be left after deleting [uris]. Not repeated screenshots: those are all meant to go. */
    fun wipedBy(uris: List<Uri>): List<DuplicateGroup> {
        val gone = uris.toSet()
        return groups.orEmpty().filter { g -> !g.repeated && g.copies.all { it.uri in gone } }
    }

    fun allMarked(group: DuplicateGroup): Boolean = marked.toSet().let { m -> group.copies.all { it.uri in m } }

    fun markedCount(group: DuplicateGroup): Int = marked.toSet().let { m -> group.copies.count { it.uri in m } }

    /** Ticks every screenshot of [group], or unticks them all if they already are. */
    fun toggleAll(group: DuplicateGroup) {
        val uris = group.copies.map { it.uri }
        if (allMarked(group)) marked.removeAll(uris.toSet())
        else marked.toSet().let { m -> marked.addAll(uris.filter { it !in m }) }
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
            if (remove.isNotEmpty() && (g.repeated || keep.isEmpty() || keep.any { isUnchanged(it) })) remove.filter { isUnchanged(it) }.map { it.uri } else emptyList()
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
        scanned = signature(library) // what is left needs no new scan
        refresh(sort = false) // the list stays where it is
        lastTrashed = uris
    }

    private companion object {
        const val IGNORED = "ignored_folders"
        const val DISMISSED = "dismissed_similar"
        const val DISMISSED_REPEATED = "dismissed_repeated_screenshots"
        const val ASKED_NOTIFICATIONS = "asked_notifications"
        /** The tabs whose files are only looked for once the tab is opened. */
        val LATER = listOf(DuplicatesTab.SIMILAR, DuplicatesTab.SCREENSHOTS)
        /** The part of the bar for exact copies when similar files are looked for too, which takes much longer. */
        const val EXACT_SHARE = 0.1f
    }
}
