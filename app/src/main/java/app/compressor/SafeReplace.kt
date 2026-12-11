package app.compressor

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Writes a compressed file over its original without ever risking the original.
 *
 * Before the original is touched, a full copy of it and a small record (.json) are written to storage that Android
 * does not clear. The record is only removed once the new file is completely written, so a record found at launch
 * means the app was stopped partway, and the copy can put the original back.
 */
object SafeReplace {

    /** A replace that was cut short and left the gallery file broken. */
    class Interrupted internal constructor(
        internal val record: File,
        internal val backup: File,
        val target: Uri,
        val name: String,
        internal val mime: String,
        internal val info: OriginalInfo,
        internal val newSize: Long,
        internal val newHash: String,
        internal val backupHash: String,
    )

    // One at a time, also across ViewModels: the launch check must not look at a replace that is still running.
    private val lock = Mutex()

    private fun dir(context: Context) = File(context.noBackupFilesDir, "replacing").apply { mkdirs() }

    /**
     * Replaces [target] with [compressed]. If anything goes wrong the original is put back and this throws.
     * On success the copy of the original is moved to [keepOriginalAs] (or dropped if null).
     */
    suspend fun replace(
        context: Context,
        target: Uri,
        compressed: File,
        entry: MediaEntry,
        info: OriginalInfo,
        keepOriginalAs: File?,
    ) = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            check(records(context).none { it.target == target }) { "Reopen the app to restore the original first." }
            val key = "${entry.id}_${System.nanoTime()}"
            val backup = File(dir(context), "$key.bin")
            val record = File(dir(context), "$key.json")

            val item = try {
                val expected = context.contentResolver.openAssetFileDescriptor(target, "r")!!.use { it.length }
                val backupHash = Originals.openUnredacted(context, target).use { input -> writeSynced(backup) { copyHashed(input, it) } }
                if (backup.length() == 0L || (expected >= 0 && backup.length() != expected)) throw IOException("Couldn't back up the original")
                val newHash = compressed.inputStream().use { copyHashed(it, null) }
                Interrupted(record, backup, target, entry.name, entry.mime, info, compressed.length(), newHash, backupHash)
                    .also(::writeRecord)
            } catch (t: Throwable) {
                // The original has not been touched yet.
                record.delete()
                backup.delete()
                throw t
            }

            try {
                Gallery.overwrite(context, target, compressed)
                if (!holds(context, target, item.newSize, item.newHash)) throw IOException("File not fully written")
            } catch (t: Throwable) {
                val reason = t.message ?: t.javaClass.simpleName
                if (!putBack(context, item)) throw IOException("$reason. Reopen the app to restore the original.", t)
                throw IOException("$reason. Original restored.", t)
            }
            Originals.restoreDates(context, target, info)

            record.delete()
            if (keepOriginalAs == null) {
                backup.delete()
            } else if (!backup.renameTo(keepOriginalAs)) {
                backup.copyTo(keepOriginalAs, overwrite = true)
                backup.delete()
            }
        }
    }

    /** Run at launch: tidies up after replaces that did finish and returns the ones that left a broken file. */
    suspend fun findInterrupted(context: Context): List<Interrupted> = withContext(Dispatchers.IO) {
        lock.withLock {
            val all = records(context)
            // A copy without a record: the app stopped before touching the original, or right after finishing.
            dir(context).listFiles().orEmpty()
                .filter { it.extension != "json" && !File(it.parentFile, "${it.nameWithoutExtension}.json").exists() }
                .forEach { it.delete() }
            all.filter { r ->
                val intact = holds(context, r.target, r.newSize, r.newHash) || holds(context, r.target, r.backup.length(), r.backupHash)
                if (intact) {
                    Originals.restoreDates(context, r.target, r.info)
                    finish(r)
                }
                !intact
            }
        }
    }

    /** True if the gallery still lists the file (it then needs the user's approval to be written). */
    fun exists(context: Context, item: Interrupted): Boolean = try {
        context.contentResolver.query(item.target, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } ?: false
    } catch (_: Exception) {
        false
    }

    /** Puts the original back in its place, or saves it as a new file if its place is gone. */
    suspend fun restore(context: Context, item: Interrupted): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            if (exists(context, item)) {
                putBack(context, item)
            } else {
                runCatching {
                    Gallery.save(context, item.backup, item.name, item.mime, item.mime.startsWith("video/"), item.info.dateTakenMs)
                    finish(item)
                }.isSuccess
            }
        }
    }

    private suspend fun putBack(context: Context, item: Interrupted): Boolean {
        val ok = runCatching {
            Gallery.overwrite(context, item.target, item.backup)
            holds(context, item.target, item.backup.length(), item.backupHash)
        }.getOrDefault(false)
        if (ok) {
            Originals.restoreDates(context, item.target, item.info)
            finish(item)
        }
        return ok
    }

    /** The record goes first: a leftover copy is harmless, a record without its copy is not. */
    private fun finish(item: Interrupted) {
        item.record.delete()
        item.backup.delete()
    }

    /** Whether [uri] contains exactly the file with this size and hash. */
    private fun holds(context: Context, uri: Uri, size: Long, hash: String): Boolean = try {
        val actual = context.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize }
        // Without the location permission Android blanks GPS data on reading, so contents can't be compared.
        actual == size && (!Originals.canReadLocation(context) || Originals.openUnredacted(context, uri).use { copyHashed(it, null) } == hash)
    } catch (_: Exception) {
        false
    }

    private fun writeRecord(r: Interrupted) {
        val json = JSONObject()
            .put("target", r.target.toString()).put("name", r.name).put("mime", r.mime)
            .put("newSize", r.newSize).put("newHash", r.newHash).put("backupHash", r.backupHash)
            .putOpt("path", r.info.path).putOpt("dateTakenMs", r.info.dateTakenMs).putOpt("dateModifiedSec", r.info.dateModifiedSec)
        // Written aside and renamed, so a record is either complete or absent.
        val tmp = File(r.record.path + ".tmp")
        writeSynced(tmp) { it.write(json.toString().toByteArray()) }
        if (!tmp.renameTo(r.record)) {
            tmp.delete()
            throw IOException("Couldn't back up the original")
        }
    }

    private fun records(context: Context): List<Interrupted> =
        dir(context).listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            val backup = File(f.parentFile, "${f.nameWithoutExtension}.bin")
            if (!backup.exists()) {
                f.delete()
                return@mapNotNull null
            }
            runCatching {
                val j = JSONObject(f.readText())
                val target = Uri.parse(j.getString("target"))
                Interrupted(
                    f, backup, target, j.getString("name"), j.getString("mime"),
                    OriginalInfo(
                        mediaUri = target,
                        dateTakenMs = if (j.has("dateTakenMs")) j.getLong("dateTakenMs") else null,
                        dateModifiedSec = if (j.has("dateModifiedSec")) j.getLong("dateModifiedSec") else null,
                        path = if (j.has("path")) j.getString("path") else null,
                    ),
                    j.getLong("newSize"), j.getString("newHash"), j.getString("backupHash"),
                )
            }.getOrNull()
        }

    private fun <T> writeSynced(file: File, write: (OutputStream) -> T): T = file.outputStream().use { out ->
        write(out).also { out.fd.sync() }
    }

    /** Copies [input] to [out] (if any) and returns its SHA-256. */
    private fun copyHashed(input: InputStream, out: OutputStream?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
            out?.write(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
