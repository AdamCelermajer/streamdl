package dev.streamdl.app.ui.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.bridge.User
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.account.AccountViewModel
import dev.streamdl.app.ui.account.Avatar
import dev.streamdl.app.ui.account.SignOutQuestion
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskMenu
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.UpdateRow
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.downloads.MoveQuestion
import dev.streamdl.app.ui.downloads.moveText
import dev.streamdl.app.ui.streams.SmartPrefs
import dev.streamdl.app.ui.theme.Palette

private enum class Group { Account, Downloads, Player, About }

/** The settings on a computer: the groups at the left, one of them at the right. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeskSettings(app: AppViewModel, onSignIn: () -> Unit) {
    val storage by app.storage.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf(Group.Downloads.name) }
    val group = Group.valueOf(name)
    BoxWithConstraints(Modifier.widthIn(max = LinesPage).fillMaxSize()) {
        val beside = maxWidth >= 720.dp
        Column {
            PageHead("Settings")
            val groups = @Composable { Group.entries.forEach { Pick(it.name, on = it == group) { name = it.name } } }
            if (beside) Row(Modifier.padding(start = PageSide, top = 16.dp)) {
                Column(Modifier.width(240.dp).padding(top = 9.dp).selectableGroup()) { groups() }
                Shown(group, app, storage, onSignIn, Modifier.weight(1f))
            } else {
                FlowRow(Modifier.padding(horizontal = PageSide, vertical = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(26.dp)) { groups() }
                Shown(group, app, storage, onSignIn, Modifier.padding(start = PageSide))
            }
        }
    }
    Platform.current.downloadFolder?.let { MoveQuestion(app, it, storage) }
}

@Composable
private fun Shown(group: Group, app: AppViewModel, storage: StorageStats?, onSignIn: () -> Unit, modifier: Modifier) = key(group) {
    val scroll = rememberScrollState()
    Column(modifier.fillMaxSize().scrolls(scroll).verticalScroll(scroll).padding(end = PageSide, bottom = PageSide)) {
        when (group) {
            Group.Account -> Account(app, onSignIn)
            Group.Downloads -> SettingLines { Downloads(app, storage) }
            Group.Player -> SettingLines { Player() }
            Group.About -> About(app)
        }
    }
}

@Composable
private fun Account(app: AppViewModel, onSignIn: () -> Unit) {
    val user by app.user.collectAsStateWithLifecycle()
    val known by app.userKnown.collectAsStateWithLifecycle()
    val current = user
    when {
        !known -> Unit
        current == null -> DeskButton("Sign in with Stremio", Modifier.padding(top = 3.dp), main = true, onClick = onSignIn)
        else -> SettingLines { SignedIn(app, current) }
    }
}

@Composable
private fun SignedIn(app: AppViewModel, user: User, vm: AccountViewModel = viewModel(key = "account") { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    var signingOut by remember { mutableStateOf(false) }
    SettingLine {
        Avatar(user, 36.dp, back = Palette.AmberDeep, letter = Palette.Amber)
        Said(user.email, Modifier.weight(1f), color = Palette.Text)
        if (state.busy) SmallWait() else if (state.synced) Said("Up to date")
        WordOnly("Sync now", enabled = !state.busy) { vm.sync() }
        WordOnly("Sign out", enabled = !state.busy) { signingOut = true }
    }
    state.error?.let { Setting(it, color = Palette.Rose) }
    if (signingOut) SignOutQuestion(app, vm, onClose = { signingOut = false })
}

@Suppress("DEPRECATION") // LocalClipboard takes no plain text on every platform.
@Composable
private fun Downloads(app: AppViewModel, storage: StorageStats?) {
    val smart by app.smartPrefs.collectAsStateWithLifecycle()
    Platform.current.downloadFolder?.let { Folder(app, it, storage) }
    Choice("Best quality", SmartPrefs.HEIGHT_CHOICES, smart.maxHeight, ::heightLabel) { app.setSmartPrefs(smart.copy(maxHeight = it)) }
    Choice("Largest movie", SmartPrefs.MOVIE_CHOICES, smart.movieGb, ::sizeLabel) { app.setSmartPrefs(smart.copy(movieGb = it)) }
    Choice("Largest episode", SmartPrefs.EPISODE_CHOICES, smart.episodeGb, ::sizeLabel) { app.setSmartPrefs(smart.copy(episodeGb = it)) }
    var languages by remember { mutableStateOf(false) }
    Choice("Subtitles with it", languagesLabel(smart.subtitles)) { languages = true }
    if (languages) SubtitlePicker(smart.subtitles, onChange = { app.setSmartPrefs(smart.copy(subtitles = it)) }) { languages = false }
    val clipboard = LocalClipboardManager.current
    Setting("Download log") { WordOnly("Copy") { app.withDownloadLog { clipboard.setText(AnnotatedString(it)); app.say("Copied") } } }
}

/** Where downloads go: a click on it opens it. And what is still somewhere else. */
@Composable
private fun Folder(app: AppViewModel, folder: DownloadFolder, storage: StorageStats?) {
    val now by folder.now.collectAsStateWithLifecycle()
    Setting("Folder") {
        val source = remember { MutableInteractionSource() }
        Box(if (now.canOpen) Modifier.press(source = source, label = "Open folder") { app.changeFolder { it.open() } } else Modifier) {
            // (A folder of the user's own has its whole path.)
            Said(if (now.usual == null) now.name else now.name.split('/', '\\').joinToString(" / "), Modifier.widthIn(max = 480.dp).padding(vertical = 9.dp))
            if (now.canOpen) Hint("Open folder", source)
        }
        val pick = { app.changeFolder { it.pick() } }
        val usuals = folder.usuals.filter { it != now.usual }
        var open by remember { mutableStateOf(false) }
        Box {
            WordOnly("Change") { if (usuals.isEmpty()) pick() else open = true }
            DeskMenu(open, onDismiss = { open = false }) { usuals.map { usual -> MenuLine(folder.nameOf(usual)) { app.changeFolder { it.use(usual) } } } + MenuLine("Choose a folder", run = pick) }
        }
    }
    if (storage != null && (storage.moving || storage.elsewhere > 0)) Setting(moveText(storage), color = Palette.TextDim) {
        if (storage.moving) SmallWait()
        WordOnly(if (storage.moving) "Stop" else "Move") { if (storage.moving) app.stopMoving() else app.moveLibrary() }
    }
}

@Composable
private fun Player() {
    // The player reads the choice each time.
    val prefs = remember { PlayerPrefs(Platform.current.settings("player")) }
    var autoplay by remember { mutableStateOf(prefs.autoplayNext) }
    Switched("Play the next episode by itself", autoplay) {
        autoplay = it
        prefs.autoplayNext = it
    }
}

@Composable
private fun About(app: AppViewModel) {
    val isFake by app.isFake.collectAsStateWithLifecycle()
    SettingLines {
        Setting("StreamDL ${Platform.current.appVersion}") { if (isFake) Said("Sample data build (no Rust core)") }
        Platform.current.updates?.let { UpdateRow(it) }
    }
    Platform.current.licenceNotice?.let { Text(it, style = DeskText.Small, color = Palette.TextDim, modifier = Modifier.padding(top = 14.dp)) }
}
