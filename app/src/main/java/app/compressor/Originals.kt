package app.compressor

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.resume

/** The original file's place in the gallery: what we need to keep its name, folder and dates. */
data class OriginalInfo(
    /** content://media/... row of the original, needed to overwrite it in place. */
    val mediaUri: Uri?,
    val dateTakenMs: Long?,
    val dateModifiedSec: Long?,
    val path: String?,
)

object Originals {

    val READ_PERMISSIONS: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun hasReadPermission(context: Context): Boolean {
        val granted = { p: String -> ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED }
        return READ_PERMISSIONS.all(granted) ||
            (Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
    }

    /** Android 12+ can let an app modify photos and videos without asking each time, if the user switches it on. */
    val canOfferManageMedia: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun canManageMedia(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)

    /** Without this Android blanks the GPS data in every photo and video the app reads. */
    fun canReadLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Opens a gallery item's exact bytes, including GPS data where that is allowed. */
    fun openUnredacted(context: Context, uri: Uri): InputStream {
        if (canReadLocation(context)) {
            try {
                context.contentResolver.openInputStream(MediaStore.setRequireOriginal(uri))?.let { return it }
            } catch (_: Exception) {
                // Not allowed for this item: read it the normal way.
            }
        }
        return context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't read the original")
    }

    /** Like [openUnredacted], but can be read more than once. Blanking the GPS data also takes time. */
    fun openFile(context: Context, uri: Uri): ParcelFileDescriptor {
        if (canReadLocation(context)) {
            try {
                context.contentResolver.openFileDescriptor(MediaStore.setRequireOriginal(uri), "r")?.let { return it }
            } catch (_: Exception) {
                // Not allowed for this item: read it the normal way.
            }
        }
        return context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Couldn't read the original")
    }

    /** Finds the MediaStore row behind whatever uri a gallery, picker or file manager gave us. */
    fun lookup(context: Context, uri: Uri, name: String, size: Long, video: Boolean): OriginalInfo {
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val candidates = buildList {
            val isPicker = uri.pathSegments.any { it.startsWith("picker") }
            if (uri.authority == MediaStore.AUTHORITY && !isPicker) {
                // File managers may share content://media/external/file/<id>, which Android refuses to let apps modify.
                // The same id in the photo or video collection is fine.
                val fileId = if ("file" in uri.pathSegments) uri.lastPathSegment?.toLongOrNull() else null
                add(if (fileId != null) android.content.ContentUris.withAppendedId(collection, fileId) else uri)
            }
            // Google Photos and the photo picker wrap the MediaStore item in their own uri.
            uri.pathSegments.firstOrNull { it.startsWith("content://media/") }?.let { add(Uri.parse(it)) }
            if (isPicker) uri.lastPathSegment?.toLongOrNull()?.let {
                add(android.content.ContentUris.withAppendedId(collection, it))
            }
            if (DocumentsContract.isDocumentUri(context, uri)) {
                runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.let(::add)
            }
        }
        for (c in candidates) {
            query(context, c, null, null)?.let { info ->
                // Make sure it is really the same file (ids can differ between picker and MediaStore).
                if (info.second == size || size <= 0) return info.first
            }
        }
        // Last resort: match by name and size in the whole collection.
        query(
            context, collection,
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.SIZE}=?",
            arrayOf(name, size.toString()),
        )?.let { return it.first }
        return OriginalInfo(null, null, null, null)
    }

    private fun query(context: Context, uri: Uri, selection: String?, args: Array<String>?): Pair<OriginalInfo, Long>? = try {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA,
        )
        context.contentResolver.query(uri, cols, selection, args, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val id = c.getLong(0)
            val itemUri = if (selection == null) uri else android.content.ContentUris.withAppendedId(uri, id)
            OriginalInfo(
                mediaUri = itemUri,
                dateTakenMs = c.getLong(2).takeIf { !c.isNull(2) && it > 0 },
                dateModifiedSec = c.getLong(3).takeIf { !c.isNull(3) && it > 0 },
                path = c.getString(4),
            ) to c.getLong(1)
        }
    } catch (_: Exception) {
        null // No permission or not a MediaStore uri.
    }

    /** Puts the original's modified date back on [uri] and makes the gallery re-read the file. */
    suspend fun restoreDates(context: Context, uri: Uri, info: OriginalInfo) {
        val path = info.path?.takeIf { info.mediaUri == uri } ?: dataPath(context, uri)
        if (path != null) {
            info.dateModifiedSec?.let { runCatching { File(path).setLastModified(it * 1000) } }
            withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine { cont ->
                    MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, _ -> if (cont.isActive) cont.resume(Unit) }
                }
            }
        }
        // The scan normally takes the date taken from the file's own metadata; set it too where Android allows.
        info.dateTakenMs?.let { taken ->
            runCatching {
                context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DATE_TAKEN, taken) }, null, null)
            }
        }
    }

    private fun dataPath(context: Context, uri: Uri): String? = try {
        @Suppress("DEPRECATION")
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }
}
