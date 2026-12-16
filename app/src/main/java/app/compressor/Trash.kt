package app.compressor

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A photo or video in Android's trash, and when Android deletes it for good (seconds since 1970). */
data class TrashItem(val item: LibraryItem, val expiresSec: Long)

/**
 * The files this app moved to Android's trash. Android doesn't say which app trashed a file, so the app keeps a list of
 * its own; files that leave the trash (restored, deleted for good, or after 30 days) are dropped from it.
 */
object AppTrash {
    private const val KEY = "trashed_by_app"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun ids(context: Context): Set<Long> = prefs(context).getStringSet(KEY, null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    fun add(context: Context, uris: List<Uri>) = save(context, ids(context) + uris.map(ContentUris::parseId))

    fun remove(context: Context, uris: List<Uri>) = save(context, ids(context) - uris.map(ContentUris::parseId).toSet())

    /** Forgets files that are no longer in the trash. */
    fun keepOnly(context: Context, ids: Set<Long>) = save(context, ids(context).intersect(ids))

    private fun save(context: Context, ids: Set<Long>) = prefs(context).edit().putStringSet(KEY, ids.mapTo(HashSet()) { it.toString() }).apply()
}

/** The photos and videos this app moved to Android's trash (Android 11 and up). */
class TrashViewModel(app: Application) : AndroidViewModel(app) {
    /** Most recently deleted first; null until loaded. */
    var items by mutableStateOf<List<TrashItem>?>(null)
        private set
    val selected = mutableStateListOf<Uri>()
    var message by mutableStateOf<String?>(null)

    @RequiresApi(Build.VERSION_CODES.R)
    fun load() {
        viewModelScope.launch {
            items = try {
                withContext(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    val all = query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false) + query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                    val ids = all.mapTo(HashSet()) { ContentUris.parseId(it.item.uri) }
                    AppTrash.keepOnly(ctx, ids)
                    val mine = AppTrash.ids(ctx)
                    // Everything stays 30 days, so what expires last was deleted last.
                    all.filter { ContentUris.parseId(it.item.uri) in mine }.sortedByDescending { it.expiresSec }
                }
            } catch (e: Exception) {
                message = "Couldn't open the trash: ${e.message ?: e.javaClass.simpleName}"
                emptyList()
            }
            val present = items.orEmpty().mapTo(HashSet()) { it.item.uri }
            selected.retainAll { it in present }
        }
    }

    val selectedBytes: Long get() = selected.toSet().let { s -> items.orEmpty().sumOf { if (it.item.uri in s) it.item.size else 0L } }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun query(collection: Uri, video: Boolean): List<TrashItem> {
        val cols = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_EXPIRES)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.MIME_TYPE)
            @Suppress("DEPRECATION") add(MediaStore.MediaColumns.DATA)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            if (video) add(MediaStore.MediaColumns.DURATION)
        }.toTypedArray()
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
        val out = ArrayList<TrashItem>()
        getApplication<Application>().contentResolver.query(collection, cols, args, null)?.use { c ->
            while (c.moveToNext()) {
                val modified = c.getLong(4)
                out += TrashItem(
                    LibraryItem(
                        uri = ContentUris.withAppendedId(collection, c.getLong(0)),
                        // Android puts ".trashed-<time>-" in front of the name while a file is in the trash.
                        name = (c.getString(1) ?: "").replace(Regex("^\\.trashed-\\d+-"), ""),
                        size = c.getLong(2),
                        date = modified * 1000,
                        folderId = "",
                        folderName = c.getString(7) ?: "",
                        durationMs = if (video && !c.isNull(8)) c.getLong(8) else 0L,
                        isGif = c.getString(5) == "image/gif",
                        path = c.getString(6) ?: "",
                        modifiedSec = modified,
                    ),
                    c.getLong(3),
                )
            }
        }
        return out
    }

    /** After Android restored or deleted [uris] for good. */
    fun onDone(uris: List<Uri>, restored: Boolean) {
        val gone = uris.toSet()
        items = items?.filter { it.item.uri !in gone }
        selected.removeAll(gone)
        message = "${if (restored) "Restored" else "Deleted"} ${if (uris.size == 1) "1 file" else "${uris.size} files"}"
    }
}
