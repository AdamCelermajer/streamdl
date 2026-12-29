package dev.streamdl.app.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import java.util.Locale

/**
 * The download notifications:
 * - the ongoing "Downloading" one, owned by the job or the foreground service while one runs;
 * - the status one for the time no job or service runs but the queue is not done: "Paused" with
 *   a Resume button, or what the queue waits for (a network connection);
 * - one "Download finished" per completed download.
 *
 * A tap on any of them opens the app on its Downloads tab.
 */
internal object DownloadNotifications {
    const val CHANNEL_ID = "downloads"
    const val FINISHED_CHANNEL_ID = "downloads_finished"
    const val NOTIFICATION_ID = 4201

    /** Finished notifications share this id and differ by tag (the download id). */
    private const val FINISHED_NOTIFICATION_ID = 4203

    /** The status notification: not tied to a job or a service, so it can stay when they end. */
    private const val STATUS_NOTIFICATION_ID = 4204

    /** While downloads run without a job (see [refreshStatus]): at most one update in this time. */
    private const val STATUS_UPDATE_MS = 1_000L

    /** The system lists a notification only some time after it was posted. */
    private const val STATUS_SETTLE_MS = 2_000L

    fun areAllowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val progress = NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of running downloads"
            setShowBadge(false)
        }
        // Quiet as well: a season can finish twenty times in a row.
        val finished = NotificationChannel(FINISHED_CHANNEL_ID, "Finished downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Tells you when a download is ready to watch"
        }
        manager.createNotificationChannels(listOf(progress, finished))
    }

    fun isActive(item: DownloadItem): Boolean =
        item.state == DownloadState.QUEUED || item.state == DownloadState.PREPARING || item.state == DownloadState.DOWNLOADING

    /** `DownloadItem.error` of a torrent that may not use mobile data. */
    private const val WAITING_FOR_WIFI = "Waiting for Wi-Fi"

    /** Something is active, and all of it waits for Wi-Fi: until then nothing is transferred. */
    fun waitsForWifi(items: List<DownloadItem>): Boolean {
        val active = items.filter(::isActive)
        return active.isNotEmpty() && active.all { it.state == DownloadState.QUEUED && it.error == WAITING_FOR_WIFI }
    }

    /** Everything a notification shows: two queues that look the same give equal values. */
    private data class Look(
        val title: String,
        val text: String,
        /** 0..100, or null for "not known". */
        val percent: Int?,
        /** A progress bar is shown (moving or, with [percent], filled). */
        val bar: Boolean,
        /** Nothing is active, something is paused: Resume in place of Pause / Cancel. */
        val paused: Boolean,
        val cancelLabel: String,
        /** Finished videos go to another folder: Stop in place of Pause / Cancel. */
        val moving: Boolean = false,
    )

    private fun name(item: DownloadItem): String = if (item.subtitle.isBlank()) item.title else "${item.title} · ${item.subtitle}"

    /** The look of the queue, or null when nothing is queued, preparing, running or paused. */
    private fun lookOf(items: List<DownloadItem>): Look? {
        val active = items.filter(::isActive)
        if (active.isEmpty()) {
            val paused = items.filter { it.state == DownloadState.PAUSED }
            if (paused.isEmpty()) return null
            val one = paused.singleOrNull()
            val total = one?.totalBytes?.takeIf { it > 0 }
            val text = when {
                one == null -> "Paused"
                total != null && one.downloadedBytes > 0 -> "Paused · ${formatBytes(one.downloadedBytes)} of ${formatBytes(total)}"
                else -> "Paused"
            }
            return Look(
                title = if (one != null) name(one) else "${paused.size} downloads paused",
                text = text,
                percent = if (one != null && total != null) ((one.downloadedBytes.coerceIn(0, total) * 100) / total).toInt() else null,
                bar = one != null && total != null,
                paused = true,
                cancelLabel = "",
            )
        }
        val running = active.filter { it.state == DownloadState.DOWNLOADING }
        val shown = running.ifEmpty { active }
        val title = if (shown.size == 1) name(shown[0]) else "Downloading ${active.size} items"

        val known = shown.filter { (it.totalBytes ?: 0L) > 0L }
        val total = known.sumOf { it.totalBytes ?: 0L }
        val done = known.sumOf { it.downloadedBytes.coerceAtMost(it.totalBytes ?: 0L) }
        val determinate = running.isNotEmpty() && known.size == shown.size && total > 0
        val percent = if (determinate) ((done * 100) / total).toInt().coerceIn(0, 100) else null
        val speed = running.sumOf { it.speedBps }

        val parts = ArrayList<String>(3)
        if (running.isEmpty()) {
            // What it waits for: "Waiting for a network connection".
            parts += shown[0].error?.takeIf { it.isNotBlank() } ?: "Preparing"
        } else {
            if (percent != null) parts += "$percent%"
            // Nothing comes: "Waiting for the network".
            if (speed <= 0) running[0].error?.takeIf { it.isNotBlank() }?.let { parts += it }
            if (speed > 0) parts += "${formatBytes(speed)}/s"
            // One alone says it itself: calmer than what the speed of this moment gives.
            val left = running.singleOrNull()?.etaSecs ?: if (speed > 0) (total - done) / speed else null
            if (percent != null && speed > 0 && left != null) parts += "${formatDuration(left)} left"
        }
        return Look(
            title = title,
            text = parts.joinToString(" · "),
            percent = percent,
            bar = !waitsForWifi(items),
            paused = false,
            cancelLabel = if (active.size > 1) "Cancel all" else "Cancel",
        )
    }

    /**
     * Builds the notification for the current queue (`items` = `DownloadsChanged.items`).
     * It belongs to a running job or service and cannot be swiped away while something is active.
     * [moving]: nothing downloads, finished videos go to another folder. [others]: only what other
     * profiles have downloads; it is not named, and there is nothing to pause here.
     */
    fun build(context: Context, items: List<DownloadItem>, moving: Boolean = false, others: Boolean = false): Notification {
        val look = when {
            moving -> Look("Moving videos", "", null, bar = true, paused = false, cancelLabel = "", moving = true)
            others -> Look("Downloading", "", null, bar = true, paused = false, cancelLabel = "")
            else -> lookOf(items)
        }
        // Nothing to show yet (the job or the service has just started and must show something).
        return build(context, look ?: Look("Downloads", "Preparing", null, bar = true, paused = false, cancelLabel = "Cancel"), ongoing = true)
    }

    private fun build(context: Context, look: Look, ongoing: Boolean): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (look.paused) android.R.drawable.ic_media_pause else android.R.drawable.stat_sys_download)
            .setContentTitle(look.title)
            .setContentText(look.text)
            .setOngoing(ongoing && !look.paused)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(if (look.paused) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (look.bar) builder.setProgress(100, look.percent ?: 0, look.percent == null)

        openDownloads(context)?.let(builder::setContentIntent)
        if (look.paused) {
            builder.addAction(0, "Resume", resume(context))
        } else if (look.moving) {
            builder.addAction(0, "Stop", action(context, DownloadActionReceiver.ACTION_STOP_MOVING, 4))
        } else if (look.cancelLabel.isNotEmpty()) {
            builder.addAction(0, "Pause", action(context, DownloadActionReceiver.ACTION_PAUSE, 1))
            builder.addAction(0, look.cancelLabel, action(context, DownloadActionReceiver.ACTION_CANCEL, 2))
        }
        return builder.build()
    }

    // --------------------------------------------------------------------------------------
    // The status notification (no job, no service)
    // --------------------------------------------------------------------------------------

    private val statusLock = Any()

    /** What this process posted last as the status notification. */
    private var statusLook: Look? = null
    private var statusPostedAt = 0L

    /** False once it was cancelled by this process and not posted since: no need to cancel again. */
    private var statusMayBeShown = true

    /**
     * The job or the service has just ended (or an action of the notification was carried out)
     * and none runs: shows what is left of the queue, "Paused" with a Resume button or what it
     * waits for; takes the notification away when nothing is left.
     */
    fun showStatus(context: Context, items: List<DownloadItem>) {
        val look = lookOf(items)
        if (look == null) cancelStatus(context) else postStatus(context, look)
    }

    /**
     * The queue changed. [running]: a job or a service is alive and shows its own notification.
     * Keeps a status notification that is on screen up to date and removes it when it no longer
     * applies; it never brings back one the user has swiped away.
     */
    fun refreshStatus(context: Context, items: List<DownloadItem>, running: Boolean) {
        if (running) {
            cancelStatus(context)
            return
        }
        val look = lookOf(items)
        if (look == null) {
            cancelStatus(context)
            return
        }
        synchronized(statusLock) {
            // Not on screen (swiped away, or never posted) as far as this process knows.
            if (!statusMayBeShown) return
            if (look == statusLook) return
            // Only the numbers moved (bytes arriving with no job: the app could not start one
            // from the background): not more often than the job would show them.
            val progressOnly = look.percent != null && statusLook?.let { it.percent != null && it.title == look.title } == true
            if (progressOnly && SystemClock.elapsedRealtime() - statusPostedAt < STATUS_UPDATE_MS) return
        }
        if (!isStatusShown(context)) {
            synchronized(statusLock) {
                // Just posted: it is about to appear, and must not stay with an old text.
                if (SystemClock.elapsedRealtime() - statusPostedAt >= STATUS_SETTLE_MS) {
                    statusMayBeShown = false
                    statusLook = null
                    return
                }
            }
        }
        postStatus(context, look)
    }

    // Both talk to the system inside the lock: what is noted here and what is on screen stay in the same order.

    fun cancelStatus(context: Context) {
        synchronized(statusLock) {
            if (!statusMayBeShown) return
            statusMayBeShown = false
            statusLook = null
            runCatching { NotificationManagerCompat.from(context).cancel(STATUS_NOTIFICATION_ID) }
        }
    }

    private fun postStatus(context: Context, look: Look) {
        val notification = build(context, look, ongoing = false)
        synchronized(statusLock) {
            statusLook = look
            statusPostedAt = SystemClock.elapsedRealtime()
            statusMayBeShown = true
            runCatching {
                @Suppress("MissingPermission") // without the permission the notification is just not shown
                NotificationManagerCompat.from(context).notify(STATUS_NOTIFICATION_ID, notification)
            }
        }
    }

    private fun isStatusShown(context: Context): Boolean = runCatching {
        context.getSystemService(NotificationManager::class.java)?.activeNotifications?.any { it.id == STATUS_NOTIFICATION_ID } == true
    }.getOrDefault(false)

    // --------------------------------------------------------------------------------------

    /** Posts "Download finished" for a download that has just completed. Stays until tapped or swiped away. */
    fun notifyFinished(context: Context, item: DownloadItem) {
        val builder = NotificationCompat.Builder(context, FINISHED_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(name(item).ifBlank { "Download finished" })
            .setContentText("Downloaded")
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        openDownloads(context)?.let(builder::setContentIntent)
        runCatching {
            @Suppress("MissingPermission") // without the permission the notification is just not shown
            NotificationManagerCompat.from(context).notify(item.id, FINISHED_NOTIFICATION_ID, builder.build())
        }
    }

    /** Takes away the "Download finished" notifications of these downloads (deleted from the device). */
    fun cancelFinished(context: Context, ids: Collection<String>) {
        val manager = NotificationManagerCompat.from(context)
        for (id in ids) runCatching { manager.cancel(id, FINISHED_NOTIFICATION_ID) }
    }

    /**
     * Opens the app on the Downloads tab: the launcher intent (so the task the launcher icon
     * opens is the one that comes forward, never a second one) plus [DownloadWork.EXTRA_OPEN_DOWNLOADS].
     * CLEAR_TOP + SINGLE_TOP: the main activity gets it in `onNewIntent` also when something
     * (the player) is on top of it.
     */
    private fun openDownloads(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        launch.putExtra(DownloadWork.EXTRA_OPEN_DOWNLOADS, true)
        return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * The Resume button of the "Paused" notification. Android 14+: it opens the app (on its
     * Downloads tab), which resumes: the transfer job that protects the downloads can only be
     * started while the app is visible. Before: a broadcast, the notification stays in the shade
     * and the foreground service may start from it.
     */
    private fun resume(context: Context): PendingIntent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                launch.putExtra(DownloadWork.EXTRA_OPEN_DOWNLOADS, true)
                launch.putExtra(DownloadWork.EXTRA_RESUME_DOWNLOADS, DownloadWork.resumeToken(context))
                return PendingIntent.getActivity(context, 3, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
        }
        return action(context, DownloadActionReceiver.ACTION_RESUME, 3)
    }

    private fun action(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, DownloadActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    // Decimal units, like every size in the app (ui/common/Format.kt).
    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        bytes >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / 1e3)
        else -> "$bytes B"
    }

    private fun formatDuration(secs: Long): String = when {
        secs >= 3600 -> "${secs / 3600} h ${(secs % 3600) / 60} min"
        secs >= 60 -> "${secs / 60} min"
        else -> "${secs.coerceAtLeast(1)} s"
    }
}
