package app.compressor

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class CompressorViewModel(app: Application) : AndroidViewModel(app) {

    val items = mutableStateListOf<MediaEntry>()
    val stats = Stats(app)

    private val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)

    var imageSettings by mutableStateOf(
        ImageSettings(
            quality = prefs.getInt("img_q", 75),
            maxDimension = prefs.getInt("img_max", 0),
            format = enumOr(prefs.getString("img_fmt", null), ImageFormat.AUTO),
        )
    )
    var videoSettings by mutableStateOf(
        VideoSettings(
            resolution = enumOr(prefs.getString("vid_res", null), VideoResolution.P1080),
            quality = enumOr(prefs.getString("vid_q", null), VideoQuality.MEDIUM),
            // Settings from v1.0.0 (version 1) always stored H.264; H.265 is the default from version 2 on.
            codec = if (prefs.getInt("settings_version", 1) >= 2) {
                enumOr(prefs.getString("vid_codec", null), VideoCodec.HEVC)
            } else {
                VideoCodec.HEVC
            },
        )
    )

    var gifSettings by mutableStateOf(
        GifSettings(
            maxWidth = prefs.getInt("gif_w", 0),
            colors = prefs.getInt("gif_colors", 128),
            maxFps = prefs.getInt("gif_fps", 15),
            output = runCatching { GifOutput.valueOf(prefs.getString("gif_out", null) ?: "") }.getOrDefault(GifOutput.GIF),
        )
    )

    /** Whether the one-time offer to turn off Android's question before each Replace was already made. */
    var manageMediaOffered: Boolean
        get() = prefs.getBoolean("manage_media_offered", false)
        set(v) = prefs.edit().putBoolean("manage_media_offered", v).apply()

    // "Decide after" became the default in settings version 3.
    var saveMode by mutableStateOf(
        if (prefs.getInt("settings_version", 1) >= 3) enumOr(prefs.getString("save_mode", null), SaveMode.ASK) else SaveMode.ASK
    )

    init {
        // Remember the chosen settings between launches.
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { Triple(imageSettings, videoSettings, saveMode) to gifSettings }.collect { (t, g) ->
                val (i, v, m) = t
                prefs.edit()
                    .putInt("img_q", i.quality).putInt("img_max", i.maxDimension).putString("img_fmt", i.format.name)
                    .putString("vid_res", v.resolution.name).putString("vid_q", v.quality.name)
                    .putString("vid_codec", v.codec.name)
                    .putInt("settings_version", 3)
                    .putString("save_mode", m.name)
                    .putInt("gif_w", g.maxWidth).putInt("gif_colors", g.colors).putInt("gif_fps", g.maxFps).putString("gif_out", g.output.name)
                    .apply()
            }
        }
    }
    var isRunning by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    private var job: Job? = null
    private val nextId = AtomicLong(System.currentTimeMillis())
    private val outDir = File(app.cacheDir, "compressed").apply {
        // Comparison files are only kept for the current session.
        deleteRecursively()
        mkdirs()
    }

    init {
        File(app.cacheDir, "update.apk").delete() // left over from an earlier update
    }

    /** Originals left broken because the app was stopped while replacing them; a safe copy of each is kept. */
    var interrupted by mutableStateOf<List<SafeReplace.Interrupted>>(emptyList())
        private set

    init {
        viewModelScope.launch { interrupted = SafeReplace.findInterrupted(getApplication()) }
    }

    /** Gallery rows of the interrupted originals that still exist, for Android's modify prompt. */
    suspend fun prepareRestore(): List<Uri> = withContext(Dispatchers.IO) {
        interrupted.filter { SafeReplace.exists(getApplication(), it) }.map { it.target }
    }

    /** Puts the interrupted originals back (after Android allowed it). */
    fun restoreInterrupted() {
        if (isRunning) return
        val todo = interrupted
        interrupted = emptyList()
        isRunning = true
        viewModelScope.launch {
            try {
                val failed = todo.count { !SafeReplace.restore(getApplication(), it) }
                message = if (failed == 0) "Restored ${todo.size} original(s)"
                else "Couldn't restore $failed. Reopen the app to retry."
            } finally {
                isRunning = false
            }
        }
    }

    /** Hides the restore question until the next launch; the safe copies are kept. */
    fun postponeRestore() {
        interrupted = emptyList()
    }

    // --- Batch totals for the current list ---
    val batchOriginal: Long get() = items.filter { it.status == ItemStatus.DONE }.sumOf { it.originalSize }
    val batchSaved: Long get() = items.filter { it.status == ItemStatus.DONE }.sumOf { it.savedBytes }
    val pendingCount: Int get() = items.count { it.status == ItemStatus.PENDING || it.status == ItemStatus.FAILED }

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val known = items.map { it.uri }.toSet()
            var skipped = 0
            val newEntries = withContext(Dispatchers.IO) {
                uris.distinct().filter { it !in known }.mapNotNull { uri ->
                    val ctx = getApplication<Application>()
                    val (name, size) = Gallery.queryNameAndSize(ctx, uri)
                    val mime = ctx.contentResolver.getType(uri)
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                        ?: ""
                    val kind = when {
                        mime == "image/gif" -> MediaKind.GIF
                        mime.startsWith("image/") -> MediaKind.IMAGE
                        mime.startsWith("video/") -> MediaKind.VIDEO
                        else -> null
                    }
                    if (kind == null) {
                        skipped++
                        null
                    } else {
                        MediaEntry(nextId.incrementAndGet(), uri, name, mime, kind, size)
                    }
                }
            }
            items.addAll(newEntries)
            if (skipped > 0) message = "Skipped $skipped unsupported file(s)"
        }
    }

    fun remove(id: Long) {
        if (isRunning) return
        val gone = items.filter { it.id == id }
        items.removeAll(gone)
        deleteSessionFiles(gone)
    }

    fun clear() {
        if (isRunning) return
        val gone = items.toList()
        items.clear()
        deleteSessionFiles(gone)
    }

    /** Frees the cached compressed files and original copies of items that left the list; gallery files stay. */
    private fun deleteSessionFiles(gone: List<MediaEntry>) {
        val files = gone.flatMap { listOfNotNull(it.outputFile, it.originalCopy) }
        if (files.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { files.forEach { File(it).delete() } }
    }

    /** Marks finished items as pending again so they are re-compressed with the current settings. */
    fun resetFinished() {
        if (isRunning) return
        for (i in items.indices) {
            val it = items[i]
            if (it.status == ItemStatus.DONE || it.status == ItemStatus.NO_GAIN) {
                items[i] = it.copy(status = ItemStatus.PENDING, progress = 0f, error = null)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    /** Queues one file again, to compress with other settings; the others stay as they are. */
    fun retry(id: Long) {
        if (isRunning) return
        update(id) { it.copy(status = ItemStatus.PENDING, progress = 0f, error = null) }
    }

    /** Keeps compressing going in the background (see [CompressService]); [ids] are the files of this run. */
    private fun keepAlive(ids: List<Long>) {
        CompressStatus.onCancel = ::cancel
        CompressStatus.current = {
            if (!isRunning) null else {
                val running = items.firstOrNull { it.status == ItemStatus.RUNNING }
                val left = items.count { it.id in ids && (it.status == ItemStatus.PENDING || it.status == ItemStatus.RUNNING) }
                CompressStatus.State((ids.size - left).coerceAtLeast(0), ids.size, running?.progress ?: 0f)
            }
        }
        CompressService.start(getApplication())
    }

    val awaitingCount: Int get() = items.count { it.awaitingChoice }

    fun compressAll(mode: SaveMode) {
        if (isRunning) return
        val queue = items.filter { it.status == ItemStatus.PENDING || it.status == ItemStatus.FAILED }.map { it.id }
        if (queue.isEmpty()) return
        isRunning = true
        keepAlive(queue)
        job = viewModelScope.launch {
            try {
                for (id in queue) compressOne(id, mode)
            } finally {
                // Anything left running after a cancel goes back to pending.
                for (i in items.indices) {
                    if (items[i].status == ItemStatus.RUNNING) items[i] = items[i].copy(status = ItemStatus.PENDING, progress = 0f)
                }
                isRunning = false
            }
        }
    }

    /**
     * Replace mode: finds each pending original's gallery row and returns them, so the screen can ask Android
     * for permission to overwrite them (one prompt for the whole batch).
     */
    suspend fun prepareReplace(): List<Uri> = withContext(Dispatchers.IO) {
        val ctx = getApplication<Application>()
        items.filter { it.status == ItemStatus.PENDING || it.status == ItemStatus.FAILED }
            .mapNotNull { e -> originalInfo(ctx, e).mediaUri }
    }

    /** "Decide after": gallery rows of the given waiting items, for Android's modify prompt. */
    suspend fun prepareChosenReplace(ids: List<Long>): List<Uri> = withContext(Dispatchers.IO) {
        val ctx = getApplication<Application>()
        ids.mapNotNull { find(it) }.filter { it.awaitingChoice }.mapNotNull { e -> originalInfo(ctx, e).mediaUri }
    }

    /** "Decide after": writes each waiting compressed file over its original (after Android allowed it). */
    fun replaceChosen(ids: List<Long>) {
        if (isRunning) return
        isRunning = true
        keepAlive(ids)
        job = viewModelScope.launch {
            val ctx = getApplication<Application>()
            var failed = 0
            try {
                for (id in ids) {
                    val e = find(id) ?: continue
                    if (!e.awaitingChoice) continue
                    try {
                        // Cancel takes effect between files, never between writing a file and recording it.
                        withContext(NonCancellable) {
                            val info = withContext(Dispatchers.IO) { originalInfo(ctx, e) }
                            val target = checkNotNull(info.mediaUri)
                            val (copy, uri) = replaceOriginal(ctx, e, target, File(e.outputFile!!), info)
                            val counted = e.originalSize - e.compressedSize
                            count(e, counted)
                            update(id) {
                                it.copy(
                                    awaitingChoice = false, replaced = true, savedUri = uri,
                                    originalCopy = copy, countedSavings = counted, error = null,
                                )
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        failed++
                        update(id) { it.copy(error = "Couldn't replace: ${t.message ?: t.javaClass.simpleName}") }
                    }
                }
            } finally {
                isRunning = false
            }
            if (failed > 0) message = "$failed file(s) couldn't be replaced"
        }
    }

    /** "Decide after": saves the waiting compressed file as a copy, leaving the original as it is. */
    fun keepBoth(id: Long) {
        if (isRunning) return
        val e = find(id) ?: return
        if (!e.awaitingChoice) return
        isRunning = true
        job = viewModelScope.launch {
            try {
                // Never stopped between saving the file and recording it.
                withContext(NonCancellable) {
                    val file = File(e.outputFile!!)
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension) ?: e.mime
                    val uri = saveCopy(getApplication(), e, file, mime)
                    val counted = e.originalSize - e.compressedSize
                    count(e, counted)
                    update(id) { it.copy(awaitingChoice = false, savedUri = uri, countedSavings = counted, error = null) }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                update(id) { it.copy(error = "Couldn't save: ${t.message ?: t.javaClass.simpleName}") }
            } finally {
                isRunning = false
            }
        }
    }

    /** Saves [file] to the gallery as a new file (dated now) named after the original, marked as compressed. */
    private suspend fun saveCopy(ctx: Application, e: MediaEntry, file: File, mime: String): Uri = withContext(Dispatchers.IO) {
        val ext = if (mime == e.mime) e.name.substringAfterLast('.', file.extension) else file.extension
        val name = "${ImageCompressor.baseName(e.name)}_compressed.$ext"
        Gallery.save(ctx, file, name, mime, mime.startsWith("video/"), dateTakenMs = null)
    }

    /**
     * Replaces [target] safely. Returns the session's copy of the untouched original, used for comparing, and the
     * gallery item the result now is.
     */
    private suspend fun replaceOriginal(ctx: Application, e: MediaEntry, target: Uri, file: File, info: OriginalInfo): Pair<String, Uri> {
        // A different type can't be written over the original; nor can anything once it was replaced by another type.
        val changes = if (e.kind == MediaKind.VIDEO) e.becomesMp4 else typeName(file.extension) != e.typeName
        if (changes || e.replaced && e.savedUri != null && e.savedUri != target) return replaceWithConverted(ctx, e, target, file, info)
        val existing = e.originalCopy
        val copy = existing?.let(::File) ?: File(outDir, "${e.id}_original")
        SafeReplace.replace(ctx, target, file, e, info, keepOriginalAs = if (existing == null) copy else null)
        return copy.absolutePath to target
    }

    /**
     * A file of another type (a PNG made into a WebP, a GIF into a WebP or MP4, a WebM into an MP4) can't be written
     * over the original's gallery item. The result is saved in the original's folder with its date, so it takes its place
     * in the gallery, and the original goes to the trash, where it can be restored for 30 days.
     */
    private suspend fun replaceWithConverted(ctx: Application, e: MediaEntry, target: Uri, file: File, info: OriginalInfo): Pair<String, Uri> =
        withContext(Dispatchers.IO + NonCancellable) {
            val copy = e.originalCopy?.let(::File) ?: File(outDir, "${e.id}_original").also { f ->
                ctx.contentResolver.openInputStream(target)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
            }
            val video = file.extension == "mp4"
            val mime = if (video) "video/mp4" else MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension) ?: "image/webp"
            val name = "${ImageCompressor.baseName(e.name)}.${file.extension}"
            val date = info.dateTakenMs ?: info.dateModifiedSec?.times(1000)
            // Galleries take a video's date from the file itself.
            if (video && date != null) setMp4Date(file, date)
            val internal = "/storage/emulated/0/"
            val folder = info.path?.takeIf { it.startsWith(internal) }?.removePrefix(internal)?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }?.plus("/")
            // Android only keeps photos and videos in some folders (not Download, for one): there, the usual one.
            val uri = folder?.let { runCatching { Gallery.save(ctx, file, name, mime, video, date, it) }.getOrNull() }
                ?: Gallery.save(ctx, file, name, mime, video, date)
            // Android reads the date from the new file itself (an MP4 says it was made now): the GIF's goes back on.
            Originals.restoreDates(ctx, uri, info.copy(dateTakenMs = date))
            try {
                ctx.contentResolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null)
                AppTrash.add(ctx, listOf(target))
                // Replacing again after changing settings: the earlier result would be left as a second copy.
                e.savedUri?.takeIf { e.replaced && it != target && it != uri }?.let { Gallery.delete(ctx, it) }
            } catch (t: Exception) {
                withContext(Dispatchers.Main) { message = "Couldn't move ${e.name} to the trash, so it's still there too" }
            }
            copy.absolutePath to uri
        }

    /**
     * Throws away an item's compressed version: the waiting result in "Decide after", or the copy saved to the
     * gallery in "Keep original" (its savings come off the total). The item leaves the list.
     */
    fun deleteCompressed(id: Long) {
        if (isRunning) return
        val e = find(id) ?: return
        if (!e.canDelete) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            // An original replaced by an earlier run stays replaced, and counted.
            if (!e.replaced) {
                e.savedUri?.let { withContext(Dispatchers.IO) { Gallery.delete(ctx, it) } }
                uncount(e)
            }
            items.removeAll { it.id == id }
            deleteSessionFiles(listOf(e))
        }
    }

    /** Takes what [e] added to the all-time total off again. */
    private fun uncount(e: MediaEntry) {
        if (e.countedSavings > 0) stats.add(-e.originalSize, -e.countedSavings, -1)
    }

    /** Adds [saved] bytes to the all-time total, in place of what an earlier run of [e] added. */
    private fun count(e: MediaEntry, saved: Long) {
        uncount(e)
        stats.add(e.originalSize, saved, 1)
    }

    private val infoCache = ConcurrentHashMap<Long, OriginalInfo>()

    /** Remembered once found (a replaced file no longer has the size it is looked up by); otherwise looked for again. */
    private fun originalInfo(ctx: Application, e: MediaEntry): OriginalInfo =
        infoCache[e.id] ?: Originals.lookup(ctx, e.uri, e.name, e.originalSize, e.kind == MediaKind.VIDEO)
            .also { if (it.mediaUri != null) infoCache[e.id] = it }

    private suspend fun compressOne(id: Long, mode: SaveMode) {
        // "Decide after" compresses exactly like Replace (same format, same checks) but writes nothing yet.
        val replace = mode != SaveMode.COPY
        val defer = mode == SaveMode.ASK
        val ctx = getApplication<Application>()
        val start = find(id) ?: return
        update(id) { it.copy(status = ItemStatus.RUNNING, progress = 0f, error = null) }

        // Undo a previous run of this item: remove its separate copy and its contribution to the totals. A replaced
        // original stays as it is, and counted, until a new version is written over it.
        if (!start.replaced) {
            start.savedUri?.let { uri -> withContext(Dispatchers.IO) { Gallery.delete(ctx, uri) } }
            uncount(start)
            update(id) { it.copy(savedUri = null, countedSavings = 0) }
        }
        start.outputFile?.let { File(it).delete() }
        update(id) { it.copy(outputFile = null, awaitingChoice = false) }

        try {
            outDir.mkdirs() // gone if the cache was cleared while the app is open
            val looked = withContext(Dispatchers.IO) { originalInfo(ctx, start) }
            // Videos always get a recording time written into the new file (an empty one becomes "now", which
            // would move the video to the top of the gallery). Use the date the gallery sorts the original by.
            val info = if (start.kind == MediaKind.VIDEO && looked.dateTakenMs == null) {
                looked.copy(dateTakenMs = looked.dateModifiedSec?.times(1000))
            } else {
                looked
            }
            // After a replace, the real original only exists in our cache copy.
            val source = start.originalCopy?.let { Uri.fromFile(File(it)) } ?: start.uri
            if (replace) {
                checkNotNull(info.mediaUri) { "Original not found. Allow photo access or use Keep original." }
                if (start.kind == MediaKind.IMAGE) {
                    check(start.mime in setOf("image/jpeg", "image/png", "image/webp")) {
                        "Can't replace ${start.mime.substringAfter('/').uppercase()}. Use Keep original."
                    }
                }
            }

            val result = when (start.kind) {
                MediaKind.IMAGE -> withContext(Dispatchers.Default) {
                    // Replacing keeps the original's format so its name and extension stay valid, except with Auto,
                    // which turns PNGs into much smaller WebP files that take their place.
                    val settings = if (replace && imageSettings.format != ImageFormat.AUTO) imageSettings.copy(format = ImageFormat.SAME) else imageSettings
                    ImageCompressor.compress(ctx, start, source, settings, outDir, keepDates = replace)
                }
                MediaKind.GIF -> withContext(Dispatchers.Default) {
                    // Progress comes from a worker thread; the list is updated on the main thread.
                    val progress = { p: Float -> viewModelScope.launch(Dispatchers.Main) { update(id) { it.copy(progress = p) } }; Unit }
                    when (gifSettings.output) {
                        GifOutput.GIF -> GifCompressor.compress(ctx, start, source, gifSettings, outDir, progress)
                        GifOutput.WEBP -> GifToWebp.convert(ctx, start, source, gifSettings, imageSettings.quality, outDir, progress)
                        GifOutput.MP4 -> GifToMp4.convert(ctx, start, source, gifSettings, videoSettings, outDir, progress)
                    }
                }
                MediaKind.VIDEO -> VideoCompressor.compress(ctx, start, videoSettings, outDir, source, info.dateTakenMs, keepDates = replace) { p ->
                    update(id) { it.copy(progress = p) }
                }
            }
            val file = result.file
            val mime = result.mime
            val size = file.length()
            // A saving so small that it shows as nothing isn't one.
            val smaller = start.originalSize - size
            val gained = smaller > 0 && (smaller >= 5_000 || smaller * 100 >= start.originalSize)
            // Cancel takes effect before or after saving, never between writing a file and recording it.
            withContext(NonCancellable) {
                var originalCopy = start.originalCopy
                val savedUri: Uri? = when {
                    !gained || defer -> if (start.replaced) start.savedUri else null
                    replace -> {
                        val (copy, uri) = replaceOriginal(ctx, start, info.mediaUri!!, file, info)
                        originalCopy = copy
                        uri
                    }
                    else -> saveCopy(ctx, start, file, mime) // Keep original
                }
                val saved = start.originalSize - size
                val written = gained && !defer
                if (written) find(id)?.let { count(it, saved) }
                update(id) {
                    it.copy(
                        status = if (gained) ItemStatus.DONE else ItemStatus.NO_GAIN,
                        progress = 1f,
                        outputFile = file.absolutePath,
                        savedUri = savedUri,
                        replaced = it.replaced || (written && replace),
                        awaitingChoice = gained && defer,
                        originalCopy = originalCopy,
                        compressedSize = size,
                        countedSavings = if (written) saved else it.countedSavings,
                        originalWidth = result.originalWidth, originalHeight = result.originalHeight,
                        originalPath = it.originalPath ?: info.path,
                        audioConverted = result.audioConverted,
                        outputWidth = result.width, outputHeight = result.height,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            update(id) { it.copy(status = ItemStatus.FAILED, error = "Image too large. Try a smaller size.") }
        } catch (e: Throwable) {
            update(id) { it.copy(status = ItemStatus.FAILED, error = e.message ?: e.javaClass.simpleName) }
        }
    }

    fun find(id: Long): MediaEntry? = items.firstOrNull { it.id == id }

    private fun update(id: Long, f: (MediaEntry) -> MediaEntry) {
        val i = items.indexOfFirst { it.id == id }
        if (i >= 0) items[i] = f(items[i])
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}
