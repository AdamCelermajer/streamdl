package dev.streamdl.app.work

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat

/**
 * Android 8-13: a foreground service that keeps the process alive while downloads run. The
 * downloading itself happens in the Rust core. (Android 14+ uses [DownloadJobService] only.)
 */
class DownloadService : Service() {
    private var monitor: DownloadMonitor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var endedIdle = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, DownloadNotifications.NOTIFICATION_ID, DownloadNotifications.build(this, emptyList()), type)
        } catch (t: Throwable) {
            // Not allowed right now (started from the background): try again when the app is opened.
            Log.w("StreamDL", "downloads: foreground service not allowed (${t.javaClass.simpleName})")
            DownloadWork.running.set(false)
            stopSelf()
            return START_NOT_STICKY
        }
        DownloadWork.running.set(true)
        if (monitor == null) DownloadDiary.workStarted(this, "service")
        // The service shows the queue from now on.
        DownloadNotifications.cancelStatus(this)
        if (wakeLock == null) {
            wakeLock = runCatching {
                getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StreamDL:downloads")
                    ?.apply { setReferenceCounted(false) }
            }.getOrNull()
            keepAwake(true)
        }
        if (monitor == null) {
            monitor = DownloadMonitor(
                this,
                onUpdate = { update ->
                    if (monitor != null) {
                        runCatching {
                            @Suppress("MissingPermission") // without the permission the notification is just not shown
                            NotificationManagerCompat.from(this).notify(DownloadNotifications.NOTIFICATION_ID, update.notification)
                        }
                    }
                },
                onIdle = {
                    endedIdle = true
                    DownloadDiary.workEnded(this, "service done")
                    monitor?.stop()
                    monitor = null
                    DownloadWork.running.set(false)
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    // What is left of the queue (paused downloads) keeps a notification with Resume.
                    DownloadWork.workEnded(this)
                },
                // The service stays (from the background it could not be started again), but the
                // phone may sleep: the Wi-Fi wakes it up.
                onWaitsForWifi = { waits -> keepAwake(!waits) },
            ).also { it.start() }
        }
        // Restarted after the process was killed: the monitor creates the core, which resumes the queue.
        return START_STICKY
    }

    private fun keepAwake(on: Boolean) {
        runCatching {
            wakeLock?.run { if (on) acquire(12 * 60 * 60 * 1000L) else if (isHeld) release() }
        }
    }

    /**
     * Android 15+: the data-sync time limit was reached. The system wants the service gone, so
     * the transfers in the Rust core stop as well: without the service they would run on
     * unprotected, for as long as the process happens to live. They go on by themselves when the
     * app is opened again.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        monitor?.stop()
        monitor = null
        DownloadWork.running.set(false)
        DownloadDiary.workEnded(this, "service stopped: time limit")
        DownloadWork.holdForSystemStop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        DownloadWork.workEnded(this)
    }

    override fun onDestroy() {
        monitor?.stop()
        monitor = null
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        DownloadWork.running.set(false)
        if (endedIdle) DownloadWork.recheckSoon(this)
        super.onDestroy()
    }
}
