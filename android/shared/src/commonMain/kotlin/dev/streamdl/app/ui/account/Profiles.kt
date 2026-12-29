package dev.streamdl.app.ui.account

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.bridge.ProfileDraft
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.Platform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The numbers a PIN has. */
internal const val PIN_LENGTH = 4

/** The page of [profile], or of one that is about to be made. */
class ProfileEdit(val profile: Profile?)

data class ProfilesState(
    /** All of the account, the main one first. */
    val all: List<Profile> = emptyList(),
    /** The id of the one that is about to open. */
    val opening: String? = null,
    /** Why it did not open. */
    val problem: String? = null,
    /** How often a wrong PIN was entered. */
    val wrongPins: Int = 0,
    /** What was changed on the page of a profile is on its way to Stremio. */
    val saving: Boolean = false,
) {
    val open: Profile? get() = all.firstOrNull { it.`open` }

    /** With one, or none, there is nothing to choose. */
    val several: Boolean get() = all.size > 1

    /** Only the main profile makes and changes profiles. Alone, it is not in the list. */
    val mayEdit: Boolean get() = all.isEmpty() || open?.main == true
}

/**
 * The profiles of the account: who is open, and opening another one. [scope] lives as long as the
 * app's window: a change of profile must not end halfway with the page it was asked on.
 */
class Profiles(private val scope: CoroutineScope, private val prefs: KeyValueStore) {
    private val _state = MutableStateFlow(ProfilesState())
    val state: StateFlow<ProfilesState> = _state

    /** The app was started in a profile whose PIN is still missing: nothing of it is shown. True from the first moment on, before the core has said so. */
    private val _locked = MutableStateFlow(prefs.getBoolean(HAS_PIN, false))
    val locked: StateFlow<Boolean> = _locked

    /** The profile whose PIN is to be entered, on a page of its own. That page takes it once. */
    val asked = MutableStateFlow<String?>(null)

    /** The profile whose page is open. */
    val edited = MutableStateFlow<ProfileEdit?>(null)

    suspend fun read(core: StreamCore) {
        val (all, locked) = withContext(ioDispatcher) { core.profiles() to (core.pinNeeded() != null) }
        _state.update { it.copy(all = all) }
        _locked.value = locked
        val hasPin = all.any { it.`open` && it.needsPin }
        if (prefs.getBoolean(HAS_PIN, false) != hasPin) prefs.putBoolean(HAS_PIN, hasPin)
    }

    /** The core cannot start: the app says so, and that is all it can show. */
    fun unknown() {
        _locked.value = false
    }

    /** One can have been made or changed on another device. Without a network the list stays as it was, and nothing is said. */
    fun refresh(ask: suspend () -> Unit = { CoreProvider.await().refreshProfiles() }) {
        scope.launch {
            try {
                ask()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (t !is CoreException.Network) _state.update { it.copy(problem = t.userMessage()) }
            }
        }
    }

    /** A click on one in a list: it opens, or its PIN is asked for. [onProblem]: told why it did not open, where [ProfilesState.problem] is not shown. */
    fun choose(profile: Profile, onProblem: (String) -> Unit = {}) {
        if (profile.`open`) return
        if (profile.needsPin && !profile.locked) asked.value = profile.id else open(profile.id, onProblem = onProblem)
    }

    /** From here on the app is told what is new by the core ([CoreEvent.AccountChanged], [CoreEvent.ProfilesChanged]). */
    fun open(id: String, pin: String? = null, onProblem: (String) -> Unit = {}) {
        if (_state.value.opening != null) return
        _state.update { it.copy(opening = id, problem = null) }
        scope.launch {
            try {
                // Where it was is still written down for the profile that is left.
                Platform.current.listening?.stop()
                CoreProvider.await().switchProfile(id, pin)
                _state.update { it.copy(opening = null) }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(opening = null, problem = if (t is CancellationException) null else t.userMessage(), wrongPins = it.wrongPins + if (t is CoreException.WrongPin && pin != null) 1 else 0)
                }
                if (t is CancellationException) throw t
                onProblem(t.userMessage())
            }
        }
    }

    /** A page for a new one, or [onFull] with how many the account can have when it has them. */
    fun add(onFull: (Int) -> Unit) {
        scope.launch {
            val most = withContext(ioDispatcher) { CoreProvider.await().profileLimit() }.toInt()
            // (The limit is not known of every account. Then Stremio says so when it is one too many.)
            if (most > 1 && _state.value.all.size >= most) onFull(most) else edit(null)
        }
    }

    fun edit(profile: Profile?) {
        clearProblem()
        edited.value = ProfileEdit(profile)
    }

    fun save(id: String?, draft: ProfileDraft) = change { it.saveProfile(id, draft) }

    fun delete(id: String) = change { it.deleteProfile(id) }

    /** The page closes when it is done, and says why when it is not. */
    private fun change(work: suspend (StreamCore) -> Unit) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true, problem = null) }
        scope.launch {
            try {
                work(CoreProvider.await())
                _state.update { it.copy(saving = false) }
                edited.value = null
            } catch (t: Throwable) {
                _state.update { it.copy(saving = false, problem = if (t is CancellationException) null else t.userMessage()) }
                if (t is CancellationException) throw t
            }
        }
    }

    fun clearProblem() = _state.update { it.copy(problem = null) }

    private companion object {
        const val HAS_PIN = "profile_has_pin"
    }
}
