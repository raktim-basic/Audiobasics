package com.rkd.audiobasics.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.rkd.audiobasics.MainActivity
import com.rkd.audiobasics.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber

/** Keeps the app running while songs download. MusicViewModel still does the downloading. */
class DownloadService : Service() {

    /** [batch] is (done, total), or null when only single songs are downloading. */
    data class Status(val batch: Pair<Int, Int>?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Download Progress", NotificationManager.IMPORTANCE_LOW)
        )
        val first = notification(status.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, first)
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audiobasics:download")
                .apply { acquire(6 * 60 * 60 * 1000L) }
        }
        watcher?.cancel()
        watcher = scope.launch {
            kotlinx.coroutines.flow.combine(
                status, com.rkd.audiobasics.cache.CacheManager.progress
            ) { current, _ -> current }.collectLatest { current ->
                if (current != null) {
                    manager.notify(ID, notification(current))
                } else {
                    // A short wait, so back-to-back downloads don't restart the service.
                    delay(3_000)
                    // Take the notification down ourselves rather than relying on the stop.
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    manager.cancel(ID)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        getSystemService(NotificationManager::class.java).cancel(ID)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(current: Status?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_cassette)
            .setContentTitle("Downloading songs")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        val song = com.rkd.audiobasics.cache.CacheManager.progress.value.values.firstOrNull()
        val batch = current?.batch
        if (batch != null && batch.second > 1) {
            val (done, total) = batch
            builder.setContentText(listOfNotNull("$done / $total", song?.first).joinToString(" · "))
                .setProgress(total, done, false)
        } else if (song != null) {
            val (title, percent) = song
            builder.setContentText(if (percent < 0) title else "$title · $percent%")
                .setProgress(100, percent.coerceAtLeast(0), percent < 0)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "cache_channel"
        private const val ID = 1001
        private val status = MutableStateFlow<Status?>(null)

        fun update(context: Context, next: Status?) {
            val wasIdle = status.value == null
            status.value = next
            if (wasIdle && next != null) {
                try {
                    context.startForegroundService(Intent(context, DownloadService::class.java))
                } catch (e: Exception) {
                    // Android can refuse this from the background; the download still runs.
                    Timber.w(e, "Couldn't start the download service")
                }
            }
        }
    }
}
