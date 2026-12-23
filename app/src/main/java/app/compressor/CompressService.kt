package app.compressor

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the compression under way has done, for its notification; set by the view model that runs it. */
object CompressStatus {
    class State(val done: Int, val total: Int, val progress: Float)

    /** Null once nothing is being compressed. Read on the main thread. */
    var current: () -> State? = { null }
    var onCancel: () -> Unit = {}
}

/**
 * Keeps the app and the processor running while files are compressed, so it goes on with the app in the background or
 * the screen off. The work itself runs in [CompressorViewModel]; this shows how far it is, and ends once it is done.
 */
class CompressService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var updates: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, "Compression progress", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) }
        )
        // Always first: Android ends the app if a service started this way doesn't do this.
        try {
            ServiceCompat.startForeground(this, PROGRESS_ID, progress(CompressStatus.current()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "compressor:compress")
                .apply { acquire(6 * 60 * 60 * 1000L) }
        }
        if (updates == null) updates = scope.launch {
            var last: CompressStatus.State? = null
            while (true) {
                val s = CompressStatus.current() ?: break
                last = s
                NotificationManagerCompat.from(this@CompressService).let { if (it.areNotificationsEnabled()) runCatching { it.notify(PROGRESS_ID, progress(s)) } }
                delay(500)
            }
            last?.let { notifyDone(it.total) }
            stop()
        }
        return START_NOT_STICKY
    }

    /** Android 15 lets a service like this run for 6 hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop()

    private fun stop() {
        updates = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        super.onDestroy()
    }

    private fun open() = PendingIntent.getActivity(
        this, 2,
        Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun progress(s: CompressStatus.State?): android.app.Notification {
        val percent = if (s == null || s.total == 0) 0 else ((s.done + s.progress) * 100 / s.total).toInt().coerceIn(0, 100)
        return NotificationCompat.Builder(this, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (s == null) "Compressing" else "Compressing ${minOf(s.done + 1, s.total)} of ${s.total}")
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open())
            .addAction(0, "Cancel", PendingIntent.getBroadcast(this, 0, Intent(this, CancelCompressReceiver::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun notifyDone(total: Int) {
        if (ScanStatus.visible) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(DONE_CHANNEL, "Compression finished", NotificationManager.IMPORTANCE_DEFAULT))
        val notification = NotificationCompat.Builder(this, DONE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Compression finished")
            .setContentText(if (total == 1) "1 file" else "$total files")
            .setContentIntent(open())
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(DONE_ID, notification) }
    }

    companion object {
        private const val PROGRESS_CHANNEL = "compress_progress"
        private const val DONE_CHANNEL = "compress_done"
        private const val PROGRESS_ID = 4
        private const val DONE_ID = 5

        /** Only while the app is on screen: Android doesn't let apps in the background start a service like this. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, CompressService::class.java))
            } catch (_: Exception) {
                // Compressing still runs, just not once Android stops the app.
            }
        }
    }
}

/** The Cancel button on the compression's notification. */
class CancelCompressReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        CompressStatus.onCancel()
    }
}
