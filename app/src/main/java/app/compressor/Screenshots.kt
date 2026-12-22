package app.compressor

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/**
 * Finds the screenshots some phones take of their lock screen by themselves when they stop charging to protect the
 * battery. Those all say so at the bottom ("Charging stopped to protect battery"), whatever the wallpaper, so the text
 * there is read: it tells them apart from other screenshots, even of the lock screen.
 */
object RepeatedScreenshots {
    /** Any one of them counts. */
    const val MIN_GROUP = 1

    /** The part of the screen that is read, from the top, as shares of its height: the lower part of the lock screen. */
    private const val FROM = 0.6f
    private const val TO = 0.97f

    /** Text is read at most this wide, which is plenty for the lock screen's small print. */
    private const val MAX_WIDTH = 1080

    /** Reading text takes a lot of memory, so only a few at once. */
    private const val AT_ONCE = 2

    /** Pictures the phone saved as screenshots, by their name or folder. */
    fun isScreenshot(item: LibraryItem): Boolean =
        item.durationMs == 0L && !item.isGif &&
            ("screenshot" in item.name.lowercase() || "screenshot" in item.folderName.lowercase() || "/screenshots" in item.dir.lowercase())

    /** "Charging stopped to protect battery", "Charging paused to protect battery", "Charging on hold to protect battery"... */
    internal fun saysChargingStopped(text: String): Boolean {
        val t = text.lowercase()
        return "charging" in t && "protect" in t && "battery" in t
    }

    /** The lock screen screenshots, newest first, as one group (or none). */
    suspend fun find(context: Context, items: List<LibraryItem>, onProgress: (Float) -> Unit): List<DuplicateGroup> = withContext(Dispatchers.Default) {
        val shots = items.filter(::isScreenshot)
        TextStore(context).use { store ->
            val known = runCatching { store.load() }.getOrDefault(emptyMap())
            val todo = shots.filter { TextStore.key(it) !in known }
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val found = try {
                val done = AtomicInteger()
                val slots = Semaphore(AT_ONCE)
                coroutineScope {
                    todo.map { item ->
                        async {
                            slots.withPermit {
                                coroutineContext.ensureActive()
                                val match = check(context, item, recognizer)
                                // Files that couldn't be read are tried again next time.
                                if (match != null) runCatching { store.save(item, match) }
                                onProgress(done.incrementAndGet().toFloat() / todo.size)
                                item.takeIf { match == true }
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
            } finally {
                recognizer.close()
            }
            runCatching { store.keepOnly(shots) }
            val all = shots.filter { known[TextStore.key(it)] == true } + found
            onProgress(1f)
            if (all.isEmpty()) emptyList()
            else listOf(DuplicateGroup("repeated lock screen", all.sortedByDescending { it.date }, repeated = true))
        }
    }

    /** Whether [item] is a lock screen screenshot; null if it can't be read. Not for the main thread. */
    internal fun check(context: Context, item: LibraryItem, recognizer: TextRecognizer): Boolean? =
        when (val bottom = readBottom(context, item)) {
            null -> null
            Bottom.Sideways -> false
            is Bottom.Read -> try {
                runCatching { saysChargingStopped(Tasks.await(recognizer.process(InputImage.fromBitmap(bottom.bitmap, 0))).text) }.getOrNull()
            } finally {
                bottom.bitmap.recycle()
            }
        }

    private sealed interface Bottom {
        class Read(val bitmap: Bitmap) : Bottom
        /** Of a game or video: not the lock screen. Remembered, so it isn't opened again. */
        data object Sideways : Bottom
    }

    /** The lower part of the screenshot, or null if it can't be read (it is tried again next time). */
    private fun readBottom(context: Context, item: LibraryItem): Bottom? = try {
        context.contentResolver.openInputStream(item.uri)?.use { input ->
            @Suppress("DEPRECATION")
            val decoder = BitmapRegionDecoder.newInstance(input, false) ?: return null
            try {
                val w = decoder.width
                val h = decoder.height
                if (h <= w) return Bottom.Sideways
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = 1
                    while (w / (inSampleSize * 2) >= MAX_WIDTH) inSampleSize *= 2
                }
                decoder.decodeRegion(Rect(0, (h * FROM).toInt(), w, (h * TO).toInt()), opts)?.let(Bottom::Read)
            } finally {
                decoder.recycle()
            }
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

/** Remembers which screenshots say charging was stopped, so each is only read once. Kept with the fingerprints. */
private class TextStore(context: Context) : SQLiteOpenHelper(context, scanDatabase(context, "lockscreen.db").path, null, 1) {
    override fun onCreate(db: SQLiteDatabase) =
        db.execSQL("CREATE TABLE seen (id INTEGER PRIMARY KEY, size INTEGER, modified INTEGER, charging INTEGER NOT NULL)")

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS seen")
        onCreate(db)
    }

    fun load(): Map<Key, Boolean> = readableDatabase.rawQuery("SELECT id, size, modified, charging FROM seen", null).use { c ->
        buildMap { while (c.moveToNext()) put(Key(c.getLong(0), c.getLong(1), c.getLong(2)), c.getInt(3) != 0) }
    }

    fun save(item: LibraryItem, charging: Boolean) {
        val key = key(item)
        writableDatabase.insertWithOnConflict("seen", null, ContentValues().apply {
            put("id", key.id)
            put("size", key.size)
            put("modified", key.modifiedSec)
            put("charging", charging)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Forgets files that were deleted or changed. */
    fun keepOnly(items: List<LibraryItem>) {
        if (items.isEmpty()) return // the library couldn't be read, rather than every screenshot being gone
        val keys = items.mapTo(HashSet(), ::key)
        val gone = readableDatabase.rawQuery("SELECT id, size, modified FROM seen", null).use { c ->
            buildList { while (c.moveToNext()) Key(c.getLong(0), c.getLong(1), c.getLong(2)).let { if (it !in keys) add(it.id) } }
        }
        for (id in gone) writableDatabase.delete("seen", "id = ?", arrayOf(id.toString()))
    }

    data class Key(val id: Long, val size: Long, val modifiedSec: Long)

    companion object {
        fun key(item: LibraryItem) = Key(ContentUris.parseId(item.uri), item.size, item.modifiedSec)
    }
}
