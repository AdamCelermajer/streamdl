package dev.streamdl.app.platform

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import dev.streamdl.app.data.AppStartup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
            if (!allowed(context)) AppStartup.frontActivity()?.askFor("home-network", ActivityResultContracts.RequestPermission(), NAME)
        }
        allowed(context)
    }
}
