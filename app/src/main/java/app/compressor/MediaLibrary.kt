package app.compressor

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/** What the in-app picker lists. */
enum class PickKind(val title: String, val all: String) {
    PHOTOS("Select photos", "All photos"), VIDEOS("Select videos", "All videos"), GIFS("Select GIFs", "All GIFs")
}

/** One photo or video on the phone, as listed by the in-app picker. */
data class LibraryItem(
    val uri: Uri,
    val name: String,
    val size: Long,
    /** What the gallery sorts by: date taken, else date modified (ms). */
    val date: Long,
    val folderId: String,
    val folderName: String,
    val durationMs: Long,
    val isGif: Boolean = false,
    /** Full path of the file, for showing where it is. */
    val path: String = "",
    val modifiedSec: Long = 0,
    /** Size in pixels, as displayed; only known for files in a group of similar ones. */
    val width: Int = 0,
    val height: Int = 0,
) {
    /** Full path of the folder the file is in. */
    val dir: String get() = path.substringBeforeLast('/', "")
}

/** A gallery album: its cover is its newest item, which is what Samsung Gallery and most others show by default. */
data class LibraryFolder(val id: String, val name: String, val count: Int, val totalSize: Long, val cover: Uri)

object MediaLibrary {

    /** The photos (not GIFs), videos or GIFs, newest first. */
    fun load(context: Context, kind: PickKind): List<LibraryItem> {
        val gif = "${MediaStore.MediaColumns.MIME_TYPE} = 'image/gif'"
        val items = when (kind) {
            PickKind.PHOTOS -> query(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, "NOT ($gif)")
            PickKind.VIDEOS -> query(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, null)
            PickKind.GIFS -> query(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, gif)
        }
        return items.sortedByDescending { it.date }
    }

    /** Every photo, GIF and video together, newest first. */
    fun loadAll(context: Context): List<LibraryItem> =
        (query(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, null) +
            query(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, null)).sortedByDescending { it.date }

    private fun query(context: Context, collection: android.net.Uri, video: Boolean, filter: String?): List<LibraryItem> {
        val cols = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.BUCKET_ID)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.MIME_TYPE)
            @Suppress("DEPRECATION") add(MediaStore.MediaColumns.DATA)
            if (video) add(MediaStore.MediaColumns.DURATION)
        }.toTypedArray()
        val items = ArrayList<LibraryItem>()
        val where = "${MediaStore.MediaColumns.SIZE} > 0" + (filter?.let { " AND $it" } ?: "")
        context.contentResolver.query(collection, cols, where, null, null)?.use { c ->
            while (c.moveToNext()) {
                val taken = if (c.isNull(3)) 0L else c.getLong(3)
                items += LibraryItem(
                    uri = ContentUris.withAppendedId(collection, c.getLong(0)),
                    name = c.getString(1) ?: "",
                    size = c.getLong(2),
                    date = if (taken > 0) taken else c.getLong(4) * 1000,
                    folderId = c.getString(5) ?: "",
                    folderName = c.getString(6) ?: "Other",
                    durationMs = if (video && !c.isNull(9)) c.getLong(9) else 0L,
                    isGif = c.getString(7) == "image/gif",
                    path = c.getString(8) ?: "",
                    modifiedSec = c.getLong(4),
                )
            }
        }
        return items
    }

    /** Albums alphabetically, with Camera, Screenshots and Download pinned to the top (in that order). */
    fun folders(items: List<LibraryItem>): List<LibraryFolder> =
        items.groupBy { it.folderId }.map { (id, list) ->
            // Items are newest first, so each folder's first item is its cover.
            LibraryFolder(id, list.first().folderName, list.size, list.sumOf { it.size }, list.first().uri)
        }.sortedWith(
            compareBy<LibraryFolder> {
                when (it.name.lowercase()) {
                    "camera" -> 0
                    "screenshots" -> 1
                    "download", "downloads" -> 2
                    else -> 3
                }
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
}

/** Coil model for a fast system thumbnail of a MediaStore item (instead of decoding the full photo/video). */
data class Thumbnail(val uri: Uri, /** Changes when the file does; without it the thumbnail isn't kept in memory. */ val version: Long? = null)

/** Keeps thumbnails in memory, so they are there at once when scrolled back to. */
class ThumbnailKeyer : coil.key.Keyer<Thumbnail> {
    override fun key(data: Thumbnail, options: coil.request.Options): String? = data.version?.let { "${data.uri}|$it" }
}

class ThumbnailFetcher(private val context: Context, private val thumb: Thumbnail) : coil.fetch.Fetcher {
    override suspend fun fetch(): coil.fetch.FetchResult {
        val bmp = context.contentResolver.loadThumbnail(thumb.uri, android.util.Size(320, 320), null)
        return coil.fetch.DrawableResult(
            drawable = android.graphics.drawable.BitmapDrawable(context.resources, bmp),
            isSampled = true,
            dataSource = coil.decode.DataSource.DISK,
        )
    }

    class Factory : coil.fetch.Fetcher.Factory<Thumbnail> {
        override fun create(data: Thumbnail, options: coil.request.Options, imageLoader: coil.ImageLoader) =
            ThumbnailFetcher(options.context, data)
    }
}
