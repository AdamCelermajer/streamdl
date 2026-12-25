package dev.streamdl.app.ui.settings

import dev.streamdl.app.ui.account.Avatar
import dev.streamdl.app.ui.account.AccountActions
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AddonsViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.streams.SmartPrefs
import dev.streamdl.app.ui.downloads.FolderSettings
import dev.streamdl.app.ui.downloads.MoveQuestion
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import dev.streamdl.app.core.ioDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsState(
    val addons: List<Addon> = emptyList(),
    val addonBusy: Boolean = false,
    val addonError: String? = null,
    val removingUrl: String? = null,
)

class SettingsViewModel : ViewModel() {
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state

    init {
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            loadAddons()
            core.events.collect { event ->
                if (event is CoreEvent.AddonsChanged || event is CoreEvent.AccountChanged) loadAddons()
            }
        }
    }

    private fun loadAddons() {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                val addons = withContext(ioDispatcher) { core.addons().distinctBy { it.transportUrl } }
                _state.update { it.copy(addons = addons) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }

    /**
     * One install or removal at a time: each is done only when the account has taken it, which
     * can take a while, and a second one started meanwhile could not tell whose answer it got.
     * True if this one may start; [removingUrl] is the addon being removed, null for an install.
     * Main thread.
     */
    private fun beginAddonChange(removingUrl: String?): Boolean {
        val now = _state.value
        if (now.addonBusy || now.removingUrl != null) return false
        _state.update { it.copy(addonBusy = removingUrl == null, removingUrl = removingUrl, addonError = null) }
        return true
    }

    /**
     * [onRefused] gets the reason when the core refuses (shown as a snackbar: the line under the
     * field can be off screen, or behind the keyboard).
     */
    fun installAddon(url: String, addons: AddonsViewModel, onRefused: (String) -> Unit, onDone: () -> Unit) {
        if (url.isBlank()) {
            _state.update { it.copy(addonError = "Paste the addon's address.") }
            return
        }
        // Checked here first: a typo is said as such, not as "cannot connect to the server".
        addonUrlProblem(url)?.let { problem ->
            _state.update { it.copy(addonError = problem) }
            return
        }
        if (!beginAddonChange(removingUrl = null)) return
        viewModelScope.launch {
            try {
                // Opens the install sheet instead when there is something to ask.
                addons.installOrAsk(addonAddress(url))
                _state.update { it.copy(addonBusy = false) }
                onDone()
                loadAddons()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val reason = HomeNetwork.explained(t.userMessage(), addonAddress(url))
                _state.update { it.copy(addonBusy = false, addonError = reason) }
                onRefused(reason)
            }
        }
    }

    /** [onRefused] gets the reason when the core refuses: the addon's row has no place for it. */
    fun removeAddon(addon: Addon, onRefused: (String) -> Unit) {
        if (!beginAddonChange(removingUrl = addon.transportUrl)) {
            // The question "Remove?" was already open when another change started.
            onRefused("${addon.name} was not removed. Try again in a moment.")
            return
        }
        viewModelScope.launch {
            try {
                CoreProvider.await().removeAddon(addon.transportUrl)
                _state.update { it.copy(removingUrl = null) }
                loadAddons()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(removingUrl = null) }
                onRefused("${addon.name} was not removed: ${t.userMessage()}")
            }
        }
    }
}

@Composable
fun SettingsScreen(app: AppViewModel, addons: AddonsViewModel, onSignIn: () -> Unit, vm: SettingsViewModel = viewModel { SettingsViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    val user by app.user.collectAsStateWithLifecycle()
    val storage by app.storage.collectAsStateWithLifecycle()
    val isFake by app.isFake.collectAsStateWithLifecycle()
    val smart by app.smartPrefs.collectAsStateWithLifecycle()

    // An address can hold the user's keys: plain `remember`, never written to the saved-state bundle.
    var addonUrl by remember { mutableStateOf("") }
    // Removing an addon asks first, like deleting a download does.
    var removing by remember { mutableStateOf<Addon?>(null) }
    val browser = LocalUriHandler.current

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("Settings")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "account") {
                Card("Account") {
                    val current = user
                    if (current != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Avatar(current, 40.dp)
                            Text(current.email, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        AccountActions(app, current)
                    } else {
                        Button(onClick = onSignIn) { Text("Sign in") }
                    }
                }
            }

            item(key = "addons") {
                Card("Addons") {
                    Button(onClick = { AppLinks.browseAddons() }) { Text("Browse addons") }
                    OutlinedTextField(
                        value = addonUrl, onValueChange = { addonUrl = it }, label = { Text("Addon address") }, singleLine = true,
                        // A configured addon's URL can carry the user's keys: the keyboard must not learn it.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // Under the field, not under the button: the first place the eye goes back to.
                    ErrorLine(state.addonError)
                    ButtonRow {
                        Button(
                            onClick = { vm.installAddon(addonUrl, addons, app::say) { addonUrl = "" } },
                            enabled = !state.addonBusy && state.removingUrl == null && addonUrl.isNotBlank(),
                        ) { Text("Install") }
                        if (state.addonBusy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    }
                    if (state.addons.isEmpty()) {
                        Text("No addons installed.", style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
                    }
                }
            }
            items(state.addons, key = { "addon:${it.transportUrl}" }, contentType = { "addon" }) { addon ->
                AddonRow(
                    addon,
                    removing = state.removingUrl == addon.transportUrl,
                    // Not while another addon is being installed or removed.
                    canRemove = !state.addonBusy && state.removingUrl == null,
                    onRemove = { removing = addon },
                    onConfigure = if (addon.configureUrl != null) ({ addons.configure(addon, browser) }) else null,
                )
            }

            if (Platform.current.hasTorrentEngine) item(key = "torrents") { TorrentCard(app::say) }
            item(key = "smart") {
                Card("Smart download") {
                    val gigabytes = { gb: Int -> if (gb == 0) "No limit" else "$gb\u00A0GB" }
                    ChoiceRow("Largest episode", SmartPrefs.EPISODE_CHOICES, smart.episodeGb, gigabytes) { app.setSmartPrefs(smart.copy(episodeGb = it)) }
                    ChoiceRow("Largest movie", SmartPrefs.MOVIE_CHOICES, smart.movieGb, gigabytes) { app.setSmartPrefs(smart.copy(movieGb = it)) }
                    ChoiceRow("Best quality", SmartPrefs.HEIGHT_CHOICES, smart.maxHeight, { if (it == 2160) "4K" else "${it}p" }) { app.setSmartPrefs(smart.copy(maxHeight = it)) }
                    val languages = remember { SmartPrefs.SUBTITLE_CHOICES.toMap() }
                    ChoiceRow("Subtitles", SmartPrefs.SUBTITLE_CHOICES.map { it.first }, smart.subtitles, { languages[it].orEmpty() }) { app.setSmartPrefs(smart.copy(subtitles = it)) }
                }
            }
            item(key = "player") { Card("Player") { PlayerSettings() } }
            item(key = "storage") {
                Card("Downloads") {
                    val stats = storage
                    if (stats != null) {
                        Text("${formatBytes(stats.downloadsBytes)} used  ·  ${formatBytes(stats.freeBytes)} free", style = MaterialTheme.typography.titleSmall)
                    }
                    Platform.current.downloadFolder?.let { FolderSettings(app, it, stats) }
                }
            }
            item(key = "about") {
                Card("About") {
                    Text("StreamDL ${Platform.current.appVersion}", style = MaterialTheme.typography.titleSmall)
                    Platform.current.licenceNotice?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                    }
                    if (isFake) Tag("Sample data build (no Rust core)", Palette.Amber)
                }
            }
            if (Platform.current.isDebug) {
                item(key = "developer") {
                    Card("Developer (debug build)") {
                        var result by remember { mutableStateOf<String?>(null) }
                        Text(
                            "Queues a 1 MB Creative Commons clip (Big Buck Bunny) as a movie download, to check the download path without an addon.",
                            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                        )
                        OutlinedButton(onClick = {
                            result = "Adding the test clip..."
                            app.startDownload(testClipStream(), testClipMeta()) { error ->
                                // The iOS UI test waits for this exact text.
                                result = error ?: "Queued: see the Downloads tab"
                                app.say(if (error == null) "Test clip queued. It is in the Downloads tab." else "The test clip was not queued: $error")
                            }
                        }) { Text("Download test clip") }
                        result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim) }
                    }
                }
            }
        }
    }

    Platform.current.downloadFolder?.let { MoveQuestion(app, it, storage) }
    val addon = removing
    if (addon != null) {
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${addon.name}?") },
            text = if (user != null) ({ Text("It is removed on all your devices.") }) else null,
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    vm.removeAddon(addon, app::say)
                }) { Text("Remove", color = Palette.Rose) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } },
            containerColor = Palette.Slate,
        )
    }
}

// Debug builds only: a small public test file, so the download path can be tried without an addon.
private const val TEST_CLIP_URL = "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4"
private const val TEST_CLIP_ID = "streamdl-test-clip"

private fun testClipStream() = StreamItem(
    id = TEST_CLIP_ID,
    name = "Test clip",
    description = "Big Buck Bunny, 10 s, 360p",
    source = StreamSource.Url(TEST_CLIP_URL),
    filename = "Big_Buck_Bunny_360_10s_1MB.mp4",
    sizeBytes = null,
    headers = emptyMap(),
    bingeGroup = null,
    addonUrl = "",
    addonName = "Developer",
    kind = "movie",
    metaId = TEST_CLIP_ID,
    videoId = TEST_CLIP_ID,
    playable = true,
    downloadable = true,
)

private fun testClipMeta() = MetaSnapshot(
    metaId = TEST_CLIP_ID,
    kind = "movie",
    name = "Big Buck Bunny",
    year = 2008,
    poster = "https://peach.blender.org/wp-content/uploads/bbb-splash.png",
    background = null,
    description = "Test clip (Creative Commons, Blender Foundation).",
    videoId = TEST_CLIP_ID,
    season = null,
    episode = null,
    episodeTitle = null,
    episodeOverview = null,
    episodeThumbnail = null,
)

@Composable
internal fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(Palette.Night).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = Palette.Amber)
        content()
    }
}

/** One setting with a few fixed values: its name, and a chip for each value. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoiceRow(name: String, choices: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { choice ->
                FilterChip(
                    selected = choice == chosen,
                    onClick = { onChoose(choice) },
                    label = { Text(label(choice)) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.Amber, selectedLabelColor = Palette.Ink),
                )
            }
        }
    }
}

@Composable
internal fun ErrorLine(text: String?) {
    if (!text.isNullOrBlank()) Text(text, style = MaterialTheme.typography.bodySmall, color = Palette.Rose)
}

@Composable
private fun AddonRow(addon: Addon, removing: Boolean, canRemove: Boolean, onRemove: () -> Unit, onConfigure: (() -> Unit)?) {
    Row(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Palette.Night).padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Logos are often wide word marks: shown whole, not cropped to the square.
        Artwork(
            addon.logo, addon.name.take(1), Modifier.size(40.dp).clip(MaterialTheme.shapes.small),
            contentScale = ContentScale.Fit, imagePadding = 3.dp,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(addon.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val description = addon.description
            if (!description.isNullOrBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onConfigure != null) TextButton(onClick = onConfigure, contentPadding = PaddingValues(0.dp)) { Text("Configure") }
        }
        when {
            removing -> CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(12.dp).size(18.dp))
            addon.`protected` -> Tag("Built in", Palette.TextDim, Modifier.padding(end = 10.dp))
            else -> IconButton(onClick = onRemove, enabled = canRemove) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove ${addon.name}", tint = if (canRemove) Palette.Rose else Palette.TextFaint)
            }
        }
    }
}

/** The buttons of a card: they wrap to a second line with large text instead of being cut off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ButtonRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}
