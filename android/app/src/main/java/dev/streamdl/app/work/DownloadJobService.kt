package dev.streamdl.app.work

import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import androidx.annotation.RequiresApi
import dev.streamdl.app.data.AppStartup

/**
 * Android 14+: the user-initiated data transfer job that keeps the process alive (and the
 * network available) while downloads run. The downloading itself happens in the Rust core.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class DownloadJobService : JobService() {
    private var monitor: DownloadMonitor? = null

    /** The job [monitor] works for: the usual one, or the one that waited for Wi-Fi. */
    private var jobId = 0

    override fun onStartJob(params: JobParameters): Boolean {
        // The other of the two jobs is at work already.
        if (monitor != null && params.jobId != jobId) return false
        jobId = params.jobId
        DownloadWork.running.set(true)
        DownloadDiary.workStarted(this, "job")
        // The job shows the queue from now on.
        DownloadNotifications.cancelStatus(this)
        // A user-initiated job must show its notification promptly.
        show(params, DownloadNotifications.build(this, emptyList()))
        monitor?.stop()
        monitor = DownloadMonitor(
            this,
            onUpdate = { update ->
                if (monitor != null) {
                    show(params, update.notification)
                    report(params, update.transferredBytes, update.estimatedBytes)
                }
            },
            onIdle = { transferred ->
                monitor?.stop()
                monitor = null
                // The last bytes, before the system closes the books on this job.
                report(params, transferred, transferred)
                DownloadWork.running.set(false)
                DownloadDiary.workEnded(this, "job done")
                jobFinished(params, false)
                DownloadWork.workEnded(this)
                DownloadWork.recheckSoon(this)
            },
            onWaitsForWifi = { waits ->
                if (waits) {
                    // A running job keeps the phone awake: this one ends, another one comes with the Wi-Fi.
                    monitor?.stop()
                    monitor = null
                    DownloadWork.running.set(false)
                    DownloadDiary.workEnded(this, "job waits for Wi-Fi")
                    DownloadWork.scheduleForWifi(this, params.jobId)
                    jobFinished(params, false)
                    DownloadWork.workEnded(this)
                }
            },
        ).also { it.start() }
        return true // still working (asynchronously)
    }

    /**
     * The job's notification, set through the job: it is shown (in the task manager) and kept
     * up to date also when the app may not post notifications, which a plain `notify` is not.
     */
    private fun show(params: JobParameters, notification: Notification) {
        runCatching {
            setNotification(params, DownloadNotifications.NOTIFICATION_ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
    }

    /** The system shows these in its task manager and uses them to judge the job. */
    private fun report(params: JobParameters, transferredBytes: Long, estimatedBytes: Long) {
        runCatching {
            val estimated = if (estimatedBytes >= 0) estimatedBytes else JobInfo.NETWORK_BYTES_UNKNOWN.toLong()
            updateEstimatedNetworkBytes(params, estimated, 0L)
            updateTransferredNetworkBytes(params, transferredBytes, 0L)
        }
    }

    /** The system stops the job (network lost, time limit, the user stopped it in the task manager). */
    override fun onStopJob(params: JobParameters): Boolean {
        // The other of the two jobs has taken over.
        if (params.jobId != jobId || monitor == null) return false
        monitor?.stop()
        monitor = null
        DownloadWork.running.set(false)
        DownloadDiary.jobStopped(this, params.stopReason)
        val again = when (params.stopReason) {
            JobParameters.STOP_REASON_USER -> {
                // Stopped by the user: the transfers in the Rust core stop too (they would go on for
                // as long as the process lives, and start again with the app), and the job does not
                // come back. The downloads stay in the queue as paused.
                DownloadWork.pauseAllNow()
                false
            }
            // No network: the core waits for it by itself, nothing is transferred meanwhile.
            // (Or no Wi-Fi: what does not need it goes on, with the usual job if that may start now.)
            JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY -> {
                if (params.jobId != DownloadWork.JOB_ID) DownloadWork.recheckSoon(this)
                true
            }
            // A new job takes its place ([DownloadWork.ensureRunning]).
            JobParameters.STOP_REASON_CANCELLED_BY_APP -> false
            else -> {
                // A time limit, a quota, the state of the device, a background restriction: the
                // system wants the work to stop, so the transfers stop as well (without the job
                // they would run on unprotected). They go on by themselves when the job runs again
                // or the app is opened; with the app in front there is nothing to wait for.
                DownloadWork.holdForSystemStop()
                if (AppStartup.isAppVisible) DownloadWork.recheckSoon(this)
                true
            }
        }
        // The job's notification goes with the job: say what the queue waits for.
        DownloadWork.workEnded(this)
        // true: run again when the constraints allow; if nothing is active then, the job ends at once.
        return again
    }

    override fun onDestroy() {
        monitor?.stop()
        monitor = null
        DownloadWork.running.set(false)
        super.onDestroy()
    }
}
