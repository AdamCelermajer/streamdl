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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.bridge.User
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.account.AccountViewModel
import dev.streamdl.app.ui.account.Avatar
import dev.streamdl.app.ui.account.SignOutQuestion
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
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
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = maxWidth >= 600.dp
        Column {
            PageHead("Settings")
            if (beside) Row(Modifier.padding(start = 14.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.width(200.dp).selectableGroup()) { Group.entries.forEach { Pick(it.name, on = it == group, Modifier.fillMaxWidth()) { name = it.name } } }
                Shown(group, app, storage, onSignIn, Modifier.weight(1f))
            } else {
                FlowRow(Modifier.padding(horizontal = PageSide - 12.dp, vertical = 8.dp).selectableGroup()) { Group.entries.forEach { Pick(it.name, on = it == group) { name = it.name } } }
                Shown(group, app, storage, onSignIn, Modifier.padding(start = PageSide))
            }
        }
    }
    Platform.current.downloadFolder?.let { MoveQuestion(app, it, storage) }
}

@Composable
private fun Shown(group: Group, app: AppViewModel, storage: StorageStats?, onSignIn: () -> Unit, modifier: Modifier) = key(group) {
    val scroll = rememberScrollState()
    Box(modifier.fillMaxSize().scrolls(scroll).verticalScroll(scroll).padding(end = PageSide, bottom = PageSide)) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
            when (group) {
                Group.Account -> Account(app, onSignIn)
                Group.Downloads -> Downloads(app, storage)
                Group.Player -> Player()
                Group.About -> About(app)
            }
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
        current == null -> Row(Modifier.padding(vertical = 8.dp)) { DeskButton("Sign in with Stremio", main = true, onClick = onSignIn) }
        else -> SignedIn(app, current)
    }
}

@Composable
private fun SignedIn(app: AppViewModel, user: User, vm: AccountViewModel = viewModel(key = "account") { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    var signingOut by remember { mutableStateOf(false) }
    SettingLine {
        Avatar(user, 32.dp, back = Palette.AmberDeep, letter = Palette.Amber)
        Text(user.email, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
    }
    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        DeskButton("Sync now", Modifier.height(32.dp), busy = state.busy) { vm.sync() }
        DeskButton("Sign out", Modifier.height(32.dp), enabled = !state.busy) { signingOut = true }
        val error = state.error
        if (error != null) Text(error, style = DeskText.Under, color = Palette.Rose, modifier = Modifier.weight(1f).padding(start = 8.dp))
        else if (state.synced) Text("Up to date.", style = DeskText.Under, color = Palette.Mint, modifier = Modifier.padding(start = 8.dp))
    }
    if (signingOut) SignOutQuestion(app, vm, onClose = { signingOut = false })
}

@Composable
private fun Downloads(app: AppViewModel, storage: StorageStats?) {
    val smart by app.smartPrefs.collectAsStateWithLifecycle()
    Platform.current.downloadFolder?.let { Folder(app, it, storage) }
    Choice("Best quality", SmartPrefs.HEIGHT_CHOICES, smart.maxHeight, ::heightLabel) { app.setSmartPrefs(smart.copy(maxHeight = it)) }
    Choice("Largest movie", SmartPrefs.MOVIE_CHOICES, smart.movieGb, ::sizeLabel) { app.setSmartPrefs(smart.copy(movieGb = it)) }
    Choice("Largest episode", SmartPrefs.EPISODE_CHOICES, smart.episodeGb, ::sizeLabel) { app.setSmartPrefs(smart.copy(episodeGb = it)) }
    Choice("Subtitles", SmartPrefs.SUBTITLE_CHOICES, SmartPrefs.SUBTITLE_CHOICES.firstOrNull { it.first == smart.subtitles }, { it?.second.orEmpty() }) {
        if (it != null) app.setSmartPrefs(smart.copy(subtitles = it.first))
    }
}

/** Where downloads go: a click on it opens it. And what is still somewhere else. */
@Composable
private fun Folder(app: AppViewModel, folder: DownloadFolder, storage: StorageStats?) {
    val now by folder.now.collectAsStateWithLifecycle()
    SettingLine {
        Text("Folder", style = DeskText.Body, color = Palette.Text)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            val source = remember { MutableInteractionSource() }
            Box(if (now.canOpen) Modifier.press(source = source, label = "Open folder") { app.changeFolder { it.open() } } else Modifier) {
                Text(
                    now.name, style = DeskText.Body, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
                if (now.canOpen) Hint("Open folder", source)
            }
        }
        val pick = { app.changeFolder { it.pick() } }
        val usuals = folder.usuals.filter { it != now.usual }
        if (usuals.isEmpty()) DeskButton("Change", Modifier.height(32.dp), onClick = pick)
        else MenuButton("Change", usuals.map { usual -> MenuItem(folder.nameOf(usual)) { app.changeFolder { it.use(usual) } } } + MenuItem("Choose a folder", run = pick))
    }
    if (storage != null && (storage.moving || storage.elsewhere > 0)) SettingLine {
        if (storage.moving) SmallWait()
        Text(moveText(storage), style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.weight(1f))
        DeskButton(if (storage.moving) "Stop" else "Move", Modifier.height(32.dp)) { if (storage.moving) app.stopMoving() else app.moveLibrary() }
    }
}

@Composable
private fun Player() {
    // The player reads the choice each time.
    val prefs = remember { PlayerPrefs(Platform.current.settings("player")) }
    var autoplay by remember { mutableStateOf(prefs.autoplayNext) }
    val name = "Play next episode automatically"
    Setting(name) {
        // Without the room for a finger around it: the row is as high as the others.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            Switch(autoplay, onCheckedChange = {
                autoplay = it
                prefs.autoplayNext = it
            }, modifier = Modifier.semantics { contentDescription = name })
        }
    }
}

/** What belongs to the version goes at the end of its row, or in a [SettingLine] below it. */
@Composable
private fun About(app: AppViewModel) {
    val isFake by app.isFake.collectAsStateWithLifecycle()
    Setting("StreamDL ${Platform.current.appVersion}") { if (isFake) Tag("Sample data build (no Rust core)", Palette.Amber) }
    Platform.current.updates?.let { UpdateRow(it) }
    Platform.current.licenceNotice?.let { Text(it, style = DeskText.Under, color = Palette.TextDim, modifier = Modifier.padding(top = 14.dp)) }
}
