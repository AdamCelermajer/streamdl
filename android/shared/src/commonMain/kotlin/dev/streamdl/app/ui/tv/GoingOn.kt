package dev.streamdl.app.ui.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.detail.targetOf
import dev.streamdl.app.ui.episodes.nextToWatch
import dev.streamdl.app.ui.home.GoOn
import dev.streamdl.app.ui.home.PlaysWhileInFront
import dev.streamdl.app.ui.home.goOn
import dev.streamdl.app.ui.home.stoppedIn
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.StreamsViewModel
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Continue watching" with OK: the video plays at once, where it was left. After an episode that was watched to its end that
 * is the next one. A title of which nothing can start opens its page.
 */
internal class GoingOn(private val app: AppViewModel, private val streams: StreamsViewModel, private val scope: CoroutineScope, private val onPage: (LibraryItem) -> Unit) {
    /** The title that is on its way to the player. */
    var starting by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    /** Pressed again, it stops. */
    fun press(item: LibraryItem) {
        val again = starting == item.id
        stop()
        if (again) return
        starting = item.id
        val mine = scope.launch { start(item) }
        job = mine
        mine.invokeOnCompletion { if (job === mine) starting = null }
    }

    fun stop() {
        job?.cancel()
        job = null
        starting = null
        streams.cancelPlay()
    }

    private suspend fun start(item: LibraryItem) {
        when (val now = placeOf(item)) {
            is GoOn.File -> PlayerLauncher.play(now.request)
            is GoOn.Stream -> {
                // (For the page that opens when it does not start.)
                TitleCache.tapped(item)
                streams.resume(now.target, orPage = true, wish = app.smartPrefs.value.wishFor(now.target.snapshot, TitleCache.details(item.kind, item.id)?.runtime))?.join()
            }
            GoOn.Page -> onPage(item)
            GoOn.Offline -> app.say("You are offline")
        }
    }

    private suspend fun placeOf(item: LibraryItem): GoOn {
        val online = Platform.current.isOnline()
        fun file(videoId: String) = app.offlineFiles.value[offlineKey(item.id, videoId)]
        val stopped = item.stoppedIn
        if (stopped != null) return goOn(item, file(stopped), online, TitleCache.details(item.kind, item.id)?.videos?.firstOrNull { it.id == stopped }?.title?.takeIf { it.isNotBlank() })
        // It is here for its new episodes.
        val meta = detailsOf(item) ?: return GoOn.Page
        val next = nextToWatch(meta.videos, Clock.System.now()) ?: return GoOn.Page
        return goOn(targetOf(meta, next), file(next.id), online)
    }

    private suspend fun detailsOf(item: LibraryItem): MetaDetail? = TitleCache.details(item.kind, item.id) ?: try {
        val core = CoreProvider.await()
        if (Platform.current.isOnline()) core.meta(item.kind, item.id).also { TitleCache.loaded(item.kind, item.id, it) } else core.savedMeta(item.kind, item.id)
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        null
    }
}

@Composable
internal fun rememberGoingOn(app: AppViewModel, onOpen: (kind: String, id: String) -> Unit, streams: StreamsViewModel = viewModel { StreamsViewModel() }): GoingOn {
    val scope = rememberCoroutineScope()
    val open by rememberUpdatedState(onOpen)
    val going = remember(app, streams) {
        GoingOn(app, streams, scope) { item ->
            TitleCache.tapped(item)
            open(item.kind, item.id)
        }
    }
    PlaysWhileInFront(streams)
    LifecycleResumeEffect(going) {
        onPauseOrDispose { going.stop() }
    }
    return going
}
