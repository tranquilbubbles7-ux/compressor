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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** How far the search for duplicates is, for the notification shown while it runs; null when nothing is searched. */
object ScanStatus {
    class State(val tab: DuplicatesTab, val progress: Float)

    val state = MutableStateFlow<State?>(null)

    /** Stops the search; set by the view model that runs it. */
    @Volatile
    var onCancel: (() -> Unit)? = null

    /** Whether the app is on screen; a finished search is only announced when it isn't. */
    @Volatile
    var visible = false
}

/**
 * Keeps the app running while it searches for similar files or repeated screenshots, which the first time means opening
 * every photo. Android stops or freezes apps soon after they leave the screen unless they show a notification like this.
 * The search itself runs in [DuplicatesViewModel]; this only shows how far it is, and ends once [ScanStatus] says it is done.
 */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var updates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        // Always first: Android ends the app if a service started this way doesn't do this, even when there is nothing left to do.
        try {
            ServiceCompat.startForeground(this, PROGRESS_ID, progress(ScanStatus.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (updates == null) updates = scope.launch {
            // Polled rather than on every change: the progress changes with each file, much more often than is worth showing.
            while (true) {
                val s = ScanStatus.state.value ?: break
                NotificationManagerCompat.from(this@ScanService).let { if (it.areNotificationsEnabled()) runCatching { it.notify(PROGRESS_ID, progress(s)) } }
                delay(500) // Android drops a notification's updates beyond a few a second
            }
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
        super.onDestroy()
    }

    private fun progress(s: ScanStatus.State?): android.app.Notification {
        val percent = ((s?.progress ?: 0f) * 100).toInt().coerceIn(0, 100)
        return NotificationCompat.Builder(this, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                when (s?.tab) {
                    DuplicatesTab.SIMILAR -> "Finding similar photos and videos"
                    DuplicatesTab.SCREENSHOTS -> "Finding lock screen screenshots"
                    else -> "Looking for duplicates"
                }
            )
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openDuplicates(this))
            .addAction(
                0, "Cancel",
                PendingIntent.getBroadcast(this, 0, Intent(this, CancelScanReceiver::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val ACTION_OPEN_DUPLICATES = "app.compressor.OPEN_DUPLICATES"
        // Not silent importance: those notifications show collapsed, which hides Cancel. Each update is silent anyway.
        private const val PROGRESS_CHANNEL = "scan_progress"
        private const val DONE_CHANNEL = "search_done"
        private const val PROGRESS_ID = 1
        private const val DONE_ID = 2

        /** Only while the app is on screen: Android doesn't let apps in the background start a service like this. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ScanService::class.java))
            } catch (_: Exception) {
                // The search still runs, just not once Android stops the app.
            }
        }

        /** Says what was found, if the search ended while the app was in the background. */
        fun notifyDone(context: Context, found: List<Pair<DuplicatesTab, Int>>) {
            if (found.isEmpty() || ScanStatus.visible) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            channels(context)
            val text = found.joinToString(" · ") { (tab, n) ->
                when (tab) {
                    DuplicatesTab.SIMILAR -> if (n == 0) "No similar files" else "$n similar ${if (n == 1) "item" else "items"}"
                    DuplicatesTab.SCREENSHOTS -> if (n == 0) "No lock screen screenshots" else "Lock screen screenshots found"
                    DuplicatesTab.EXACT -> "$n duplicates"
                }
            }
            val notification = NotificationCompat.Builder(context, DONE_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Search finished")
                .setContentText(text)
                .setContentIntent(openDuplicates(context))
                .setAutoCancel(true)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(DONE_ID, notification) }
        }

        private fun openDuplicates(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_DUPLICATES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun channels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.deleteNotificationChannel("search") // the first progress channel, which was silent
            manager.createNotificationChannel(
                NotificationChannel(PROGRESS_CHANNEL, "Scan progress", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) }
            )
            manager.createNotificationChannel(NotificationChannel(DONE_CHANNEL, "Search finished", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}

/** The Cancel button on the search's notification. */
class CancelScanReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ScanStatus.onCancel?.invoke()
    }
}
