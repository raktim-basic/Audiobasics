package com.rkd.audiobasics.api.account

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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Keeps the app running while first-time library setup or an upload works in the background. It does no
 * syncing itself: [LibraryFlow] and [LibraryUpload] do the work, and this only shows its progress.
 */
class SetupService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Library setup", NotificationManager.IMPORTANCE_LOW)
        )
        val first = notification("Reading your account...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, first)
        }
        if (wakeLock == null) {
            // Keeps the CPU awake with the screen off. The timeout is only a safety net.
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audiobasics:setup")
                .apply { acquire(6 * 60 * 60 * 1000L) }
        }
        watcher?.cancel()
        watcher = scope.launch {
            combine(LibraryFlow.state, LibraryFlow.setupRunning, LibraryUpload.state) { flow, setup, upload ->
                Triple(flow, setup, upload)
            }.collect { (flow, setup, upload) ->
                if (upload is UploadState.Running) {
                    manager.notify(ID, notification("${upload.step} (${upload.done} of ${upload.total})", "Uploading your library"))
                } else if (!setup) {
                    stopSelf()
                } else if (flow is LibraryFlowState.Working) {
                    manager.notify(ID, notification(flow.message))
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+ limits how long this kind of service may run, and crashes apps that ignore it. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(text: String, title: String = "Setting up your library"): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_cassette)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "library_setup"
        private const val ID = 4201

        /** Setup still runs if Android refuses the service; it just isn't protected. */
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, SetupService::class.java))
            } catch (e: Exception) {
                Timber.tag("Sync").w(e, "Couldn't start the setup service")
            }
        }
    }
}
