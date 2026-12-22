package app.compressor

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/**
 * Moves new lock screen screenshots to the trash as the phone takes them, when switched on in the scan options.
 * Android wakes [AutoDeleteService] when pictures change, so nothing has to keep running. Trashing without a question
 * needs "All files access".
 */
@RequiresApi(Build.VERSION_CODES.R)
object AutoDelete {
    private const val ENABLED = "auto_delete_lock_screen"
    /** When it was switched on (seconds): screenshots from before are left to the Lock screen tab. */
    private const val SINCE = "auto_delete_since"
    /** Screenshots already read, by id, so one restored from the trash isn't deleted again. */
    private const val CHECKED = "auto_delete_checked"
    private const val WATCH_JOB = 1
    private const val CATCH_UP_JOB = 2
    private const val CHANNEL = "auto_delete"
    private const val NOTIFICATION_ID = 3

    /** One check at a time, as both jobs may run at once. */
    private val lock = Mutex()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Switched on, and still allowed to do it. */
    fun isOn(context: Context) = prefs(context).getBoolean(ENABLED, false) && Environment.isExternalStorageManager()

    fun setOn(context: Context, on: Boolean) {
        val edit = prefs(context).edit().putBoolean(ENABLED, on)
        if (on) edit.putLong(SINCE, System.currentTimeMillis() / 1000).remove(CHECKED)
        edit.apply()
        if (on) start(context) else context.getSystemService(JobScheduler::class.java).run { cancel(WATCH_JOB); cancel(CATCH_UP_JOB) }
    }

    /**
     * Makes sure new screenshots are watched for, and looks for any missed (Android forgets the watch when the phone
     * restarts or the app is force stopped).
     */
    fun start(context: Context) {
        if (!isOn(context)) return
        val jobs = context.getSystemService(JobScheduler::class.java)
        // Scheduling a job again would stop it if it is running.
        if (jobs.getPendingJob(WATCH_JOB) == null) watch(context)
        if (jobs.getPendingJob(CATCH_UP_JOB) == null) {
            jobs.schedule(JobInfo.Builder(CATCH_UP_JOB, service(context)).setOverrideDeadline(0).build())
        }
    }

    /** Runs the service once pictures change. Such a job only fires once, so it is scheduled again after each run. */
    fun watch(context: Context) {
        val images = JobInfo.TriggerContentUri(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
        context.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(WATCH_JOB, service(context))
                .addTriggerContentUri(images)
                // A moment for the screenshot to be written completely.
                .setTriggerContentUpdateDelay(1_000)
                .setTriggerContentMaxDelay(5_000)
                .build()
        )
    }

    fun isWatchJob(params: JobParameters) = params.jobId == WATCH_JOB

    private fun service(context: Context) = ComponentName(context, AutoDeleteService::class.java)

    private class Shot(val item: LibraryItem, val trashed: Boolean)

    /** Reads the screenshots saved since the last check and trashes those of the lock screen. */
    suspend fun check(context: Context) = lock.withLock {
        if (!isOn(context)) return@withLock
        val ignored = prefs(context).getStringSet("ignored_folders", null).orEmpty()
        var deleted = 0
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val tried = HashSet<Long>()
            // Again until nothing is new: more may be saved while the text of these is read.
            while (true) {
                val shots = screenshots(context) ?: break
                val checked = prefs(context).getStringSet(CHECKED, null).orEmpty()
                val todo = shots.filter { s ->
                    val id = ContentUris.parseId(s.item.uri)
                    !s.trashed && id.toString() !in checked && s.item.dir !in ignored && tried.add(id)
                }
                // Those that are gone for good are forgotten.
                val present = shots.mapTo(HashSet()) { ContentUris.parseId(it.item.uri).toString() }
                val done = checked.filterTo(HashSet()) { it in present }
                for (shot in todo) {
                    coroutineContext.ensureActive()
                    // One that can't be read is tried again next time.
                    val match = RepeatedScreenshots.check(context, shot.item, recognizer) ?: continue
                    if (match) {
                        if (!trash(context, shot.item.uri)) continue
                        deleted++
                    }
                    done += ContentUris.parseId(shot.item.uri).toString()
                }
                if (done != checked) prefs(context).edit().putStringSet(CHECKED, done).apply()
                if (todo.isEmpty()) break
            }
        } finally {
            recognizer.close()
            if (deleted > 0) notifyDeleted(context, deleted)
        }
    }

    /** Screenshots saved since it was switched on, those in the trash included; null if they couldn't be listed. */
    private fun screenshots(context: Context): List<Shot>? = try {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.IS_TRASHED,
        )
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DATE_ADDED} >= ? AND ${MediaStore.MediaColumns.SIZE} > 0")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(prefs(context).getLong(SINCE, 0).toString()))
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(collection, cols, args, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val item = LibraryItem(
                        uri = ContentUris.withAppendedId(collection, c.getLong(0)),
                        name = c.getString(1) ?: "",
                        size = c.getLong(2),
                        date = c.getLong(3) * 1000,
                        folderId = "",
                        folderName = c.getString(4) ?: "",
                        durationMs = 0,
                        isGif = c.getString(5) == "image/gif",
                        path = c.getString(6) ?: "",
                        modifiedSec = c.getLong(3),
                    )
                    if (RepeatedScreenshots.isScreenshot(item)) add(Shot(item, c.getInt(7) != 0))
                }
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun trash(context: Context, uri: Uri): Boolean = try {
        val done = context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null) > 0
        if (done) AppTrash.add(context, listOf(uri))
        done
    } catch (_: Exception) {
        false
    }

    /** Says what was deleted, quietly. Tapping it opens the trash, to restore it. */
    private fun notifyDeleted(context: Context, count: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Auto-deleted screenshots", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_TRASH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (count == 1) "Lock screen screenshot deleted" else "$count lock screen screenshots deleted")
            .setContentText("In the trash for 30 days")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
    }
}

/** Run by Android when pictures changed; only scheduled on Android 11 and up. */
class AutoDeleteService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = HashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        running[params.jobId] = scope.launch {
            runCatching { AutoDelete.check(this@AutoDeleteService) }
            ensureActive() // stopped by Android, which then runs the job again
            launch(Dispatchers.Main) {
                // Scheduling the watch again ends this run of it, so it comes last.
                if (AutoDelete.isWatchJob(params) && AutoDelete.isOn(this@AutoDeleteService)) AutoDelete.watch(this@AutoDeleteService)
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }
}

/**
 * Gets the app started after the phone restarts or the app is updated, which starts watching again
 * (see [CompressorApp]).
 */
class AutoDeleteStarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {}
}
