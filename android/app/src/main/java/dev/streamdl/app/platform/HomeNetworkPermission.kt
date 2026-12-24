package dev.streamdl.app.platform

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.streamdl.app.data.AppStartup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android 17's permission to reach other devices at home (its question is about "nearby devices").
 * Older versions have no such question. See [HomeNetwork] for when it is asked.
 */
internal object HomeNetworkPermission {
    private const val NAME = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val ANDROID_17 = 37

    /** Two that need it at once: one question. */
    private val oneAtATime = Mutex()

    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 || context.checkSelfPermission(NAME) == PackageManager.PERMISSION_GRANTED

    /** Android itself no longer asks when the user has said no twice: the answer is no at once. */
    suspend fun ask(context: Context): Boolean = withContext(Dispatchers.Main) {
        oneAtATime.withLock {
            if (!allowed(context)) front()?.let { askIn(it) }
        }
        allowed(context)
    }

    /** What the user looks at; the app may just be opening. */
    private suspend fun front(): ComponentActivity? = withTimeoutOrNull(5_000) {
        while (AppStartup.resumedActivity == null) delay(100)
        AppStartup.resumedActivity as? ComponentActivity
    }

    private suspend fun askIn(activity: ComponentActivity) {
        val answered = CompletableDeferred<Unit>()
        // The activity is closed under the question: nobody would tell.
        val closed = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) answered.complete(Unit) }
        var launcher: ActivityResultLauncher<String>? = null
        try {
            activity.lifecycle.addObserver(closed)
            launcher = activity.activityResultRegistry.register("home-network", ActivityResultContracts.RequestPermission()) { answered.complete(Unit) }
            launcher.launch(NAME)
            answered.await()
        } finally {
            launcher?.unregister()
            activity.lifecycle.removeObserver(closed)
        }
    }
}
