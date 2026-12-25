package dev.streamdl.app.platform

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.streamdl.app.data.AppStartup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the user looks at; the app may just be opening. */
internal suspend fun AppStartup.frontActivity(): ComponentActivity? = withTimeoutOrNull(5_000) {
    while (resumedActivity == null) delay(100)
    resumedActivity as? ComponentActivity
}

/** Opens a question or a picker of the system and waits for its answer. Null: none came. */
internal suspend fun <I, O> ComponentActivity.askFor(key: String, contract: ActivityResultContract<I, O>, input: I): O? = withContext(Dispatchers.Main) {
    val answer = CompletableDeferred<O?>()
    // The activity is closed under the question: nobody would tell.
    val closed = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) answer.complete(null) }
    var launcher: ActivityResultLauncher<I>? = null
    try {
        lifecycle.addObserver(closed)
        launcher = activityResultRegistry.register(key, contract) { answer.complete(it) }
        launcher.launch(input)
        answer.await()
    } finally {
        launcher?.unregister()
        lifecycle.removeObserver(closed)
    }
}
