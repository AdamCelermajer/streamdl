package dev.streamdl.app.work

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.job.JobParameters
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import dev.streamdl.app.BuildConfig
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.data.AppStartup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What the system does to the downloads in the background, for the core's diary (Settings, "Copy
 * download log"): only fixed texts, never a title or an address. And whether it has stopped them in
 * a way the user can forbid, which the Downloads page then offers.
 */
internal object DownloadDiary {
    private const val PREFS = "streamdl.work"

    /** Boolean: the job or the service was at work and has not ended in order. */
    private const val KEY_WORKING = "working"

    /** Boolean: see [stoppedInBackground]. */
    private const val KEY_STOPPED = "stopped_in_background"

    /** While downloads run and nobody looks: how they stand, once in this time. */
    private const val EVERY_MS = 30_000L

    /** The work looks once a second: after a gap this long the device has held the app still. */
    private const val STILL_MS = 5_000L
    private const val LONG_STILL_MS = 60_000L

    private val stopped = MutableStateFlow(false)

    /** The system has stopped downloads in the background, and its battery setting for the app may be why. */
    val stoppedInBackground: StateFlow<Boolean> = stopped.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun write(what: String) {
        AppStartup.appScope.launch(Dispatchers.IO) { runCatching { CoreProvider.get().logDownloads(what) } }
    }

    /** The process has started: how the one before ended, if it was at work. */
    fun processStarted(context: Context) {
        val before = prefs(context)
        stopped.value = before.getBoolean(KEY_STOPPED, false) && !mayRunFreely(context)
        val wasWorking = before.getBoolean(KEY_WORKING, false)
        before.edit().remove(KEY_WORKING).apply()
        val end = lastEnd(context)
        write("app started, ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}; ${rights(context)}" + if (wasWorking) "; ended before while downloading: ${end?.second ?: "unknown"}" else "")
        if (wasWorking && end != null && end.first in ENDED_BY_DEVICE) offer(context)
    }

    private val ENDED_BY_DEVICE = setOf(
        ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_OTHER, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, ApplicationExitInfo.REASON_FREEZER,
    )

    private fun lastEnd(context: Context): Pair<Int, String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val info = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
        }.getOrNull() ?: return null
        val name = when (info.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "by itself"
            ApplicationExitInfo.REASON_SIGNALED -> "killed, signal ${info.status}"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash"
            ApplicationExitInfo.REASON_ANR -> "did not answer"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "by the user"
            ApplicationExitInfo.REASON_FREEZER -> "frozen"
            ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
            else -> "reason ${info.reason}"
        }
        return info.reason to name
    }

    /** What the device allows the app. */
    private fun rights(context: Context): String {
        val limited = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && context.getSystemService(ActivityManager::class.java).isBackgroundRestricted
        val power = context.getSystemService(PowerManager::class.java)
        val data = context.getSystemService(ConnectivityManager::class.java)?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        return listOfNotNull(
            if (limited) "background restricted" else if (mayRunFreely(context)) "battery unrestricted" else "battery optimised",
            if (power?.isPowerSaveMode == true) "power saving on" else null,
            if (data) "data saver on" else null,
            if (DownloadNotifications.areAllowed(context)) null else "notifications off",
        ).joinToString()
    }

    private fun mayRunFreely(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    fun workStarted(context: Context, kind: String) {
        prefs(context).edit().putBoolean(KEY_WORKING, true).apply()
        write("$kind started, ${where(context)}")
    }

    fun workEnded(context: Context, how: String) {
        prefs(context).edit().remove(KEY_WORKING).apply()
        write(how)
    }

    /** The system has stopped the job: [JobParameters.getStopReason]. */
    fun jobStopped(context: Context, reason: Int) {
        val name = when (reason) {
            JobParameters.STOP_REASON_USER -> "the user"
            JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "no network"
            JobParameters.STOP_REASON_TIMEOUT -> "time limit"
            JobParameters.STOP_REASON_QUOTA -> "quota"
            JobParameters.STOP_REASON_DEVICE_STATE -> "device state"
            JobParameters.STOP_REASON_BACKGROUND_RESTRICTION -> "background restriction"
            JobParameters.STOP_REASON_APP_STANDBY -> "app standby"
            JobParameters.STOP_REASON_PREEMPT -> "other work first"
            JobParameters.STOP_REASON_SYSTEM_PROCESSING -> "system busy"
            JobParameters.STOP_REASON_CANCELLED_BY_APP -> "the app"
            JobParameters.STOP_REASON_ESTIMATED_APP_LAUNCH_TIME_CHANGED -> "launch time"
            else -> "reason $reason"
        }
        workEnded(context, "job stopped: $name, ${where(context)}, ${rights(context)}")
        if (reason == JobParameters.STOP_REASON_QUOTA || reason == JobParameters.STOP_REASON_DEVICE_STATE ||
            reason == JobParameters.STOP_REASON_BACKGROUND_RESTRICTION || reason == JobParameters.STOP_REASON_APP_STANDBY
        ) offer(context)
    }

    /** Whether the app is looked at, the screen, and the network. */
    private fun where(context: Context): String {
        val screen = context.getSystemService(PowerManager::class.java)?.isInteractive != false
        return "${if (AppStartup.isAppVisible) "app open" else "background"}, ${if (screen) "screen on" else "screen off"}, ${network(context)}"
    }

    private fun network(context: Context): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return "no network"
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "cable"
            else -> "other network"
        }
        val vpn = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) " with VPN" else ""
        val held = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        return "$kind$vpn (system says ${caps.linkDownstreamBandwidthKbps / 1000} Mbit/s)" + if (held) ", suspended" else ""
    }

    /** Looked at once a second while the job or the service is at work. */
    class Watch(private val context: Context) {
        private var lookedAt = SystemClock.elapsedRealtime()
        private var wroteAt = lookedAt
        private var seen: Pair<Boolean, Boolean>? = null

        fun look() {
            val now = SystemClock.elapsedRealtime()
            val gap = now - lookedAt
            lookedAt = now
            if (gap > STILL_MS) write("the app was held still for ${gap / 1000} s")
            val screen = context.getSystemService(PowerManager::class.java)?.isInteractive != false
            val visible = AppStartup.isAppVisible
            if (gap > LONG_STILL_MS && !visible) offer(context)
            val changed = seen != null && seen != (screen to visible)
            seen = screen to visible
            val hidden = !visible || !screen
            if (changed || (hidden && now - wroteAt >= EVERY_MS)) {
                wroteAt = now
                write(where(context))
            }
        }
    }

    // ---- the setting -------------------------------------------------------------------------

    private fun offer(context: Context) {
        if (mayRunFreely(context)) return
        prefs(context).edit().putBoolean(KEY_STOPPED, true).apply()
        stopped.value = true
    }

    /** Until it happens again. */
    fun dismissOffer(context: Context) {
        prefs(context).edit().remove(KEY_STOPPED).apply()
        stopped.value = false
    }

    /** The system's own page about the app, where its battery use is allowed. */
    fun openSetting(context: Context) {
        val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { (AppStartup.resumedActivity ?: context).startActivity(page) }
        dismissOffer(context)
    }
}
