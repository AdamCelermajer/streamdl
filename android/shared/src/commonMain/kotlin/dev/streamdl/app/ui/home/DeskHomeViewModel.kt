package dev.streamdl.app.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.detail.TitleCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the big picture says of its title. */
internal data class TopFacts(
    val kind: String, val id: String, val logo: String?, val year: String?, val runtime: String?, val genres: List<String>, val rating: String?, val description: String?,
)

/** A catalog says a part of it, the title's details ([meta]) the rest. */
internal fun topFacts(item: MetaPreview, meta: MetaDetail?) = TopFacts(
    item.kind, item.id, item.logo?.ifBlank { null } ?: meta?.logo, item.releaseInfo?.ifBlank { null } ?: meta?.releaseInfo ?: item.year?.toString(), meta?.runtime,
    item.genres.ifEmpty { meta?.genres.orEmpty() }.take(2), item.imdbRating?.ifBlank { null } ?: meta?.imdbRating, item.description?.ifBlank { null } ?: meta?.description,
)

/**
 * What the computer's Home shows beyond the rows ([HomeViewModel]): more of the title in the big picture,
 * and the pictures of the titles in progress. Main thread only.
 */
internal class DeskHomeViewModel : ViewModel() {
    var top by mutableStateOf<TopFacts?>(null)
        private set

    /** The title of the big picture is in the library. Null: not known yet. */
    var inLibrary by mutableStateOf<Boolean?>(null)
        private set
    var libraryBusy by mutableStateOf(false)
        private set
    private var topJob: Job? = null

    /** All there is to know of [top] was found. */
    private var topKnown = false

    init {
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            core.events.collect { if (it is CoreEvent.LibraryChanged && !libraryBusy) top?.let { now -> readLibrary(now.id) } }
        }
    }

    /** [item] is in the big picture. */
    fun show(item: MetaPreview) {
        val same = top?.let { it.kind == item.kind && it.id == item.id } == true
        if (same && (topKnown || topJob?.isActive == true)) return
        topJob?.cancel()
        topKnown = Kinds.hasLogo(item.kind)
        if (!same) {
            top = topFacts(item, TitleCache.details(item.kind, item.id))
            inLibrary = null
        }
        topJob = viewModelScope.launch {
            readLibrary(item.id)
            if (!topKnown) details(item.kind, item.id)?.let {
                top = topFacts(item, it)
                topKnown = true
            }
        }
    }

    private suspend fun readLibrary(id: String) = quietly {
        val state = withContext(ioDispatcher) { CoreProvider.await().titleState(id) }
        if (top?.id == id) inLibrary = state.inLibrary
    }

    fun toggleLibrary(onError: (String) -> Unit) {
        val title = top ?: return
        val add = inLibrary != true
        if (libraryBusy) return
        libraryBusy = true
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                if (add) core.addToLibrary(title.kind, title.id) else core.removeFromLibrary(title.id)
                if (top?.id == title.id) inLibrary = add
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                onError(t.userMessage())
            } finally {
                libraryBusy = false
            }
        }
    }

    private val looks = mutableStateMapOf<String, CardLook>()
    private val found = HashSet<String>()
    private fun keyOf(item: LibraryItem) = "${item.id}|${item.stoppedIn}"

    /** Null: not known yet ([find]). */
    fun look(item: LibraryItem): CardLook? = if (item.hasScenes) looks[keyOf(item)] else cardLook(item, null)

    /** Asked by a card that is in sight. */
    suspend fun find(item: LibraryItem) {
        val key = keyOf(item)
        if (!item.hasScenes || key in found) return
        val meta = details(item.kind, item.id)
        // (Offline: the poster until it can be asked for.)
        if (meta != null || Platform.current.isOnline()) found += key
        looks[key] = cardLook(item, meta)
    }

    /** What is known of a title: in memory, on the device, else its addon is asked. Null: nothing. */
    private suspend fun details(kind: String, id: String): MetaDetail? = TitleCache.details(kind, id) ?: quietly {
        val core = CoreProvider.await()
        core.savedMeta(kind, id) ?: if (Platform.current.isOnline()) core.meta(kind, id).also { TitleCache.loaded(kind, id, it) } else null
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        null
    }
}
