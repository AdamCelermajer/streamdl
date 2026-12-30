package dev.streamdl.app.ui.settings

import dev.streamdl.app.ui.desk.sideRoom
import dev.streamdl.app.ui.desk.scrolls
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.Sample
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.account.AccountSheet
import dev.streamdl.app.ui.account.Avatar
import dev.streamdl.app.ui.addons.AddonsViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.common.OutlinedButton
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.downloads.FolderSettings
import dev.streamdl.app.ui.downloads.MoveQuestion
import dev.streamdl.app.ui.streams.SmartPrefs
import dev.streamdl.app.ui.theme.Palette

@Suppress("DEPRECATION") // LocalClipboard takes no plain text on every platform.
@Composable
fun SettingsScreen(app: AppViewModel, addons: AddonsViewModel, onSignIn: () -> Unit) {
    val user by app.user.collectAsStateWithLifecycle()
    val storage by app.storage.collectAsStateWithLifecycle()
    val isFake by app.isFake.collectAsStateWithLifecycle()
    val smart by app.smartPrefs.collectAsStateWithLifecycle()
    val installed by addons.installed.collectAsStateWithLifecycle()
    var account by remember { mutableStateOf(false) }

    if (onTv) TvSettings(app, user, installed.size, smart, storage, onSignIn) { account = true }
    else Column(Modifier.fillMaxSize()) {
        // The cards are in the middle: the page's name stands above them, not at the window's edge.
        ScreenHeader("Settings", Modifier.padding(horizontal = (sideRoom(640.dp) - 4.dp).coerceAtLeast(0.dp)))
        val list = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize().scrolls(list),
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "account") {
                Card {
                    val current = user
                    if (current != null) PageRow(current.email, start = { Avatar(current, 32.dp) }) { account = true }
                    else PageRow("Sign in", onClick = onSignIn)
                    PageRow("Addons", value = installed.size.takeIf { it > 0 }?.let { "$it installed" }) { AppLinks.browseAddons() }
                }
            }
            item(key = "downloads") {
                Card("Downloads") {
                    Platform.current.downloadFolder?.let { FolderSettings(app, it, storage) }
                    ChoiceRow("Largest episode", SmartPrefs.EPISODE_CHOICES, smart.episodeGb, ::sizeLabel) { app.setSmartPrefs(smart.copy(episodeGb = it)) }
                    ChoiceRow("Largest movie", SmartPrefs.MOVIE_CHOICES, smart.movieGb, ::sizeLabel) { app.setSmartPrefs(smart.copy(movieGb = it)) }
                    ChoiceRow("Best quality", SmartPrefs.HEIGHT_CHOICES, smart.maxHeight, ::heightLabel) { app.setSmartPrefs(smart.copy(maxHeight = it)) }
                    var languages by remember { mutableStateOf(false) }
                    PageRow("Subtitles", languagesLabel(smart.subtitles)) { languages = true }
                    if (languages) SubtitlePicker(smart.subtitles, onChange = { app.setSmartPrefs(smart.copy(subtitles = it)) }) { languages = false }
                    val clipboard = LocalClipboardManager.current
                    PageRow("Copy download log") { app.withDownloadLog { clipboard.setText(AnnotatedString(it)); app.say("Copied") } }
                }
            }
            item(key = "player") {
                Card {
                    // The player reads the choice each time.
                    val prefs = remember { PlayerPrefs(Platform.current.settings("player")) }
                    var autoplay by remember { mutableStateOf(prefs.autoplayNext) }
                    SwitchRow("Play next episode automatically", autoplay) {
                        autoplay = it
                        prefs.autoplayNext = it
                    }
                    if (Platform.current.asksForSmallWindow) {
                        var small by remember { mutableStateOf(prefs.smallWindow) }
                        SwitchRow("Picture in picture (beta)", small) {
                            small = it
                            prefs.smallWindow = it
                        }
                    }
                }
            }
            item(key = "about") {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("StreamDL ${Platform.current.appVersion}", style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                    Platform.current.licenceNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint) }
                    if (isFake) Tag("Sample data build (no Rust core)", Palette.Amber)
                }
            }
            if (Platform.current.isDebug) {
                item(key = "developer") {
                    Card("Developer (debug build)") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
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
                        if (Platform.current.hasTorrentEngine) OutlinedButton(onClick = { PlayerLauncher.play(testTorrent()) }) { Text("Play test torrent") }
                        result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim) }
                        }
                    }
                }
            }
        }
    }

    Platform.current.downloadFolder?.let { MoveQuestion(app, it, storage) }
    val current = user
    if (account && current != null) AccountSheet(app, current, onDismiss = { account = false })
}

internal fun sizeLabel(gb: Int): String = if (gb == 0) "No limit" else "$gb\u00A0GB"

internal fun heightLabel(height: Int): String = if (height == 2160) "4K" else "${height}p"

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

/** Tears of Steel (Creative Commons, Blender Foundation), from the people who share it. */
private fun testTorrent(): PlayRequest {
    val id = "streamdl-test-torrent"
    val source = StreamSource.Torrent("209c8226b299b308beaf2b9cd3fb49212dbd13ec", fileIdx = null, trackers = listOf("udp://tracker.opentrackr.org:1337/announce"))
    val stream = testClipStream().copy(id = id, name = "Test torrent", description = "Tears of Steel", source = source, filename = null, metaId = id, videoId = id)
    return PlayRequest(url = "", title = "Tears of Steel", kind = stream.kind, metaId = id, videoId = id, stream = stream)
}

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
