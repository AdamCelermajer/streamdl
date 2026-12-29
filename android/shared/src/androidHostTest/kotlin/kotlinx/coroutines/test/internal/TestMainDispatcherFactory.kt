@file:OptIn(InternalCoroutinesApi::class)
@file:Suppress("unused")

package kotlinx.coroutines.test.internal

import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.internal.MainDispatcherFactory

/**
 * `Dispatchers.Main` of the tests on this computer, where there is no Android: one thread, as there. The coroutines
 * library looks for a class of just this name (that of its own `kotlinx-coroutines-test`, which is not used here).
 */
class TestMainDispatcherFactory : MainDispatcherFactory {
    override val loadPriority: Int = Int.MAX_VALUE
    override fun createDispatcher(allFactories: List<MainDispatcherFactory>): MainCoroutineDispatcher = OneThread(atOnce = false)
}

private class OneThread(private val atOnce: Boolean) : MainCoroutineDispatcher() {
    override val immediate: MainCoroutineDispatcher by lazy { if (atOnce) this else OneThread(atOnce = true) }
    override fun isDispatchNeeded(context: CoroutineContext) = !atOnce || Thread.currentThread() !== thread
    override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)

    private companion object {
        @Volatile
        var thread: Thread? = null
        val executor = Executors.newSingleThreadExecutor { run -> Thread(run, "main of the tests").also { it.isDaemon = true; thread = it } }
    }
}
