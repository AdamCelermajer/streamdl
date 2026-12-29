package dev.streamdl.app.ui.addons

import androidx.compose.ui.platform.UriHandler
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.AddonOffer
import dev.streamdl.app.bridge.AppLink
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.IptvLogin
import dev.streamdl.app.bridge.IptvState
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.ui.settings.addonAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The install sheet: one addon, looked at and not installed yet. */
data class AddonSheetState(
    /** The only part of its address that is shown. */
    val host: String,
    /** What the sheet shows: from the public list at first, then as the addon itself says it. */
    val addon: Addon? = null,
    /** What can be done with it. Null: it is still being looked at, or it could not be. */
    val choice: SheetChoice? = null,
    /** Of [SheetChoice.ReplaceOrAdd]: the address of the copy to replace. */
    val replace: String? = null,
    val error: String? = null,
    /** Asking again can help (no connection, no answer). */
    val canRetry: Boolean = false,
    /** Being installed. */
    val working: Boolean = false,
)

/** The login of the IPTV subscription, being typed. */
data class IptvForm(
    /** The installed one that is changed. Null: a new one. */
    val addon: Addon? = null,
    /** What the form begins with. */
    val login: IptvLogin? = null,
    val working: Boolean = false,
    val problem: String? = null,
)

/**
 * Installing, replacing and removing addons, for every screen: the sheet of a `stremio://` link,
 * the list of addons. Lives as long as the activity: an install goes on when its sheet
 * is closed. [say] shows a line in the snackbar.
 */
class AddonsViewModel(private val say: (String) -> Unit) : ViewModel() {
    private val _installed = MutableStateFlow<List<Addon>>(emptyList())
    val installed: StateFlow<List<Addon>> = _installed

    /** [installed] is what there is, not only empty because nobody has looked yet. */
    private val _known = MutableStateFlow(false)
    val known: StateFlow<Boolean> = _known

    private val _sheet = MutableStateFlow<AddonSheetState?>(null)
    val sheet: StateFlow<AddonSheetState?> = _sheet

    /** The addresses that are being installed or removed from a list. */
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy

    /** False: the profile that is open may not change them. */
    private val _mayChange = MutableStateFlow(true)
    val mayChange: StateFlow<Boolean> = _mayChange

    /** The addon to be removed, while the user is asked. */
    private val _removing = MutableStateFlow<Addon?>(null)
    val removing: StateFlow<Addon?> = _removing

    /** The IPTV login, while it is open. */
    private val _iptv = MutableStateFlow<IptvForm?>(null)
    val iptv: StateFlow<IptvForm?> = _iptv

    /** How it stands with the IPTV subscription; null: there is none. */
    private val _iptvState = MutableStateFlow<IptvState?>(null)
    val iptvState: StateFlow<IptvState?> = _iptvState

    /** The address of each addon that was installed as a new one. */
    private val _added = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val added: SharedFlow<String> = _added

    /** The address the sheet is for. Never shown. */
    private var sheetUrl = ""
    private var checkJob: Job? = null

    /** The installed addon whose page was opened by [configure] last. */
    private var configured: Addon? = null

    /** The order the user has just given the addons, until the core has it: their addresses. */
    private var wanted: List<String>? = null
    private var arranging: Job? = null

    init {
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            reload()
            core.events.collect {
                if (it is CoreEvent.AddonsChanged || it is CoreEvent.AccountChanged) reload()
                else if (it is CoreEvent.IptvChanged) reloadIptv()
            }
        }
    }

    private suspend fun reload() {
        try {
            val core = CoreProvider.await()
            val addons = withContext(ioDispatcher) {
                _mayChange.value = core.profiles().none { it.`open` && !it.managesAddons }
                core.addons().distinctBy { it.transportUrl }
            }
            _installed.value = wanted?.let { order -> arranged(addons, order) { it.transportUrl } } ?: addons
            _known.value = true
            reloadIptv()
            viewModelScope.launch { HomeNetwork.askOnce(addons.map { it.transportUrl }) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
        }
    }

    /** The installed IPTV addon: the app itself is its server, and has its settings. */
    private fun iptvAddon(): Addon? = _installed.value.firstOrNull { it.iptv }

    private suspend fun reloadIptv() {
        val addon = iptvAddon()
        _iptvState.value = if (addon == null) null else runCatching { CoreProvider.await().iptvState(addon.transportUrl) }.getOrNull()
    }

    /** Opens the login of the IPTV subscription: the installed one's, or an empty one. */
    fun openIptv() {
        viewModelScope.launch {
            // (A profile that may not change its addons does not see the login either.)
            if (!_mayChange.value) return@launch say("This profile may not change its addons.")
            val addon = iptvAddon()
            _iptv.value = IptvForm(addon, addon?.let { CoreProvider.await().iptvLogin(it.transportUrl) })
        }
    }

    fun closeIptv() {
        _iptv.value = null
    }

    /** Signs in, and installs the addon with this login: in the place of the one that is there. */
    fun saveIptv(login: IptvLogin) {
        val form = _iptv.value ?: return
        if (form.working) return
        _iptv.value = form.copy(working = true, problem = null)
        viewModelScope.launch {
            val problem = try {
                HomeNetwork.ask(login.server)
                CoreProvider.await().configureIptv(login, form.addon?.transportUrl)
                null
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                HomeNetwork.explained(t.userMessage(), login.server)
            }
            if (problem == null) {
                reload()
                // The sheet that led here was about the addon as it was.
                close()
                say("Signed in to IPTV. Your lists are being downloaded.")
            }
            val open = _iptv.value?.working == true
            if (open) _iptv.value = if (problem == null) null else form.copy(problem = problem)
            else if (problem != null) say("IPTV: $problem")
        }
    }

    fun refreshIptv() {
        val addon = iptvAddon() ?: return
        viewModelScope.launch {
            runCatching { CoreProvider.await().refreshIptv(addon.transportUrl) }
            reloadIptv()
        }
    }

    suspend fun parse(link: String): AppLink = CoreProvider.await().parseLink(link)

    /** Opens the sheet for the addon at [url]. [known]: what the public list says of it. */
    fun show(url: String, host: String, known: Addon? = null) {
        sheetUrl = url
        _sheet.value = AddonSheetState(host = host, addon = known)
        check()
    }

    fun retry() = check()

    fun close() {
        checkJob?.cancel()
        _sheet.value = null
    }

    private fun check() {
        val url = sheetUrl
        checkJob?.cancel()
        _sheet.update { it?.copy(choice = null, error = null) }
        checkJob = viewModelScope.launch {
            try {
                present(look(url))
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _sheet.update { it?.copy(error = HomeNetwork.explained(t.userMessage(), url), canRetry = t !is CoreException.InvalidInput) }
            }
        }
    }

    /** What the addon at [url] is. Throws what the core says when it cannot be told. */
    private suspend fun look(url: String): AddonOffer {
        HomeNetwork.ask(url)
        val core = CoreProvider.await()
        return HomeNetwork.within(url) { core.checkAddon(url) } ?: throw CoreException.Network("The addon did not answer.")
    }

    private fun present(offer: AddonOffer) {
        val choice = choiceFor(offer)
        sheetUrl = offer.addon.transportUrl
        _sheet.value = AddonSheetState(
            host = offer.addon.host, addon = offer.addon, choice = choice,
            replace = (choice as? SheetChoice.ReplaceOrAdd)?.copies?.first()?.transportUrl,
        )
    }

    private fun choiceFor(offer: AddonOffer): SheetChoice =
        sheetChoice(offer, configured?.let { opened -> _installed.value.firstOrNull { it.transportUrl == opened.transportUrl } })

    /** Of several copies: the one that "Replace" replaces. */
    fun chooseCopy(copy: Addon) = _sheet.update { it?.copy(replace = copy.transportUrl) }

    /** The sheet's button: installs or updates; with [replace], in the place of the chosen copy. */
    fun install(replace: Boolean) {
        val shown = _sheet.value ?: return
        val addon = shown.addon ?: return
        if (shown.working || shown.choice == null) return
        val old = shown.replace.takeIf { replace }
        val url = sheetUrl
        _sheet.value = shown.copy(working = true, error = null)
        viewModelScope.launch {
            // The user may have closed the sheet, or opened it for another link, meanwhile.
            val stillShown = { _sheet.value?.working == true && sheetUrl == url }
            try {
                val core = CoreProvider.await()
                if (old != null) core.replaceAddon(url, old) else core.installAddon(url)
                configured = null
                reload()
                if (stillShown()) _sheet.value = null
                say(
                    when {
                        old != null -> "${addon.name} was replaced."
                        shown.choice == SheetChoice.Update -> "${addon.name} was updated."
                        else -> "${addon.name} was installed."
                    },
                )
                if (old == null && shown.choice == SheetChoice.Install) _added.tryEmit(url)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val reason = t.userMessage()
                if (stillShown()) _sheet.update { it?.copy(working = false, error = reason, canRetry = false) }
                else say("${addon.name} was not installed: $reason")
            }
        }
    }

    /**
     * Installs the addon at [url] when there is nothing to ask the user; else (it must be
     * configured first, it is installed with other settings, it is on the internet without
     * encryption) the sheet opens. Says so when it was
     * installed: the new addon is at the end of the list. Throws what the core says when it cannot be. False: it asks.
     */
    suspend fun installOrAsk(url: String): Boolean {
        val offer = look(url)
        val choice = choiceFor(offer)
        if ((choice != SheetChoice.Install && choice != SheetChoice.Update) || offer.addon.notEncrypted) {
            checkJob?.cancel()
            present(offer)
            return false
        }
        CoreProvider.await().installAddon(offer.addon.transportUrl)
        reload()
        say("${offer.addon.name} was installed.")
        if (choice == SheetChoice.Install) _added.tryEmit(offer.addon.transportUrl)
        return true
    }

    /** An address that was typed or pasted. [onDone]: null, or what went wrong; and whether it is installed now, or the sheet asks first. */
    fun installAddress(typed: String, onDone: (problem: String?, installed: Boolean) -> Unit) {
        val url = addonAddress(typed)
        change(url) {
            var installed = false
            val problem = try {
                // Opens the sheet instead when there is something to ask.
                installed = installOrAsk(url)
                null
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                HomeNetwork.explained(t.userMessage(), url)
            }
            onDone(problem, installed)
        }
    }

    /** "Install" in the public list. */
    fun installFromList(addon: Addon) = change(addon.transportUrl) {
        try {
            installOrAsk(addon.transportUrl)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            say("${addon.name} was not installed: ${t.userMessage()}")
        }
    }

    /** Asks first: [removing]. */
    fun askRemove(addon: Addon?) {
        _removing.value = addon
    }

    fun remove(addon: Addon) = change(addon.transportUrl) {
        try {
            CoreProvider.await().removeAddon(addon.transportUrl)
            reload()
            // The sheet was about this addon.
            if (sheetUrl == addon.transportUrl) close()
            if (_iptv.value?.addon?.transportUrl == addon.transportUrl) closeIptv()
            say("${addon.name} was removed.")
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            say("${addon.name} was not removed: ${t.userMessage()}")
        }
    }

    /** Puts the addons with these addresses in this order, in the places they have between them. */
    fun arrange(urls: List<String>) {
        val after = arranged(_installed.value, urls) { it.transportUrl }
        if (after == _installed.value) return
        _installed.value = after
        wanted = after.map { it.transportUrl }
        // Moved again before the account has answered: the last order counts.
        if (arranging?.isActive == true) return
        arranging = viewModelScope.launch {
            while (true) {
                val order = wanted ?: break
                val problem = try {
                    CoreProvider.await().arrangeAddons(order)
                    null
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    t.userMessage()
                }
                if (wanted !== order) continue
                wanted = null
                if (problem != null) say("The order was not saved: $problem")
            }
            reload()
        }
    }

    private fun change(url: String, block: suspend () -> Unit) {
        if (url in _busy.value) return
        _busy.update { it + url }
        viewModelScope.launch {
            try {
                block()
            } finally {
                _busy.update { it - url }
            }
        }
    }

    /**
     * Opens the addon's configure page in the browser. Its "Install" button is a `stremio://`
     * link that comes back here with the configured address. The IPTV addon is set up in the app.
     */
    fun configure(addon: Addon, browser: UriHandler) {
        if (addon.iptv) return openIptv()
        val page = addon.configureUrl ?: return
        configured = installedAs(addon, _installed.value)
        // The exception's own text has the address in it.
        if (runCatching { browser.openUri(page) }.isFailure) say("No browser can open the page of ${addon.name}.")
    }
}
