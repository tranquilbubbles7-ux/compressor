package app.compressor

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

object Gallery {

    /** Writes [file] over an existing gallery item (needs the user's write approval for [uri]). Use [SafeReplace]. */
    fun overwrite(context: Context, uri: Uri, file: File) {
        context.contentResolver.openFileDescriptor(uri, "wt")!!.use { pfd ->
            java.io.FileOutputStream(pfd.fileDescriptor).use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
                out.fd.sync() // really on disk before the caller drops its backup
            }
        }
    }

    /** Copies [file] into [folder] (else Pictures/Compressor or Movies/Compressor) and returns its MediaStore uri. */
    fun save(context: Context, file: File, displayName: String, mime: String, isVideo: Boolean, dateTakenMs: Long?, folder: String? = null): Uri {
        val cr = context.contentResolver
        val collection = if (isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder ?: if (isVideo) "Movies/Compressor" else "Pictures/Compressor")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            dateTakenMs?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        }
        val uri = cr.insert(collection, values) ?: error("Could not create file in gallery")
        try {
            cr.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw e
        }
        return uri
    }

    /** Removes a copy this app saved earlier (apps may delete their own MediaStore entries). */
    fun delete(context: Context, uri: Uri) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }

    fun queryNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "file"
        var size = -1L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
        } catch (_: Exception) {
        }
        if (size <= 0) {
            size = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0
            } catch (_: Exception) {
                0
            }
        }
        return name to size
    }
}
