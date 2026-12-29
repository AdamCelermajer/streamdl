package dev.streamdl.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.bridge.User
import dev.streamdl.app.platform.DownloadFolder.Usual
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.streams.SmartPrefs
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.tv.MenuFoot
import dev.streamdl.app.ui.tv.PanelRow
import dev.streamdl.app.ui.tv.RowsFrom
import dev.streamdl.app.ui.tv.RowsHeading
import dev.streamdl.app.ui.tv.RowsWide
import dev.streamdl.app.ui.tv.SidePanel
import dev.streamdl.app.ui.tv.SmallScene
import dev.streamdl.app.ui.tv.StandsStill
import dev.streamdl.app.ui.tv.TopFade
import dev.streamdl.app.ui.tv.TvSide
import dev.streamdl.app.ui.tv.WideRow
import kotlinx.coroutines.launch

/** A part of the settings, and its sign. */
private enum class Part(val label: String, val icon: ImageVector) {
    Account("Account", House.person), Addons("Addons", House.addon), Downloads("Downloads", House.download), Player("Player", House.play), About("About", House.info)
}

/** A setting: what it is, how it is set, and what OK does. */
private class Setting(val part: Part, val name: String, val value: String?, val sign: ImageVector?, val run: () -> Unit)

/** The open choice of one setting. */
private class Choice(val title: String, val items: List<MenuItem>)

/** All settings are one list at the right; the parts at the left say where in it one is, and jump there. */
@Composable
internal fun TvSettings(app: AppViewModel, user: User?, addons: Int, iptv: String?, smart: SmartPrefs, stats: StorageStats?, onSignIn: () -> Unit, onAccount: () -> Unit) {
    var choice by remember { mutableStateOf<Choice?>(null) }
    var licences by remember { mutableStateOf(false) }
    val folder = Platform.current.downloadFolder
    val folderNow = folder?.now?.collectAsStateWithLifecycle()?.value
    val prefs = remember { PlayerPrefs(Platform.current.settings("player")) }
    var autoplay by remember { mutableStateOf(prefs.autoplayNext) }
    var matchRate by remember { mutableStateOf(prefs.matchRate) }
    var decodeSound by remember { mutableStateOf(prefs.decodeSound) }

    fun <T> pick(name: String, options: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) =
        Setting(Part.Downloads, name, label(chosen), House.updown) { choice = Choice(name, options.map { option -> MenuItem(label(option), option == chosen) { onChoose(option) } }) }

    val gigabytes = { gb: Int -> if (gb == 0) "No limit" else "$gb GB" }
    var languages by remember { mutableStateOf(false) }
    val rows = listOfNotNull(
        if (user != null) Setting(Part.Account, user.email, null, House.right, onAccount) else Setting(Part.Account, "Sign in", "Not signed in", House.right, onSignIn),
        Setting(Part.Addons, "Addons", if (addons == 0) "None" else "$addons installed", House.right) { AppLinks.browseAddons() },
        iptv?.let { Setting(Part.Addons, "IPTV", it, House.right) { AppLinks.iptv.value = true } },
        if (folder != null && folderNow != null) Setting(Part.Downloads, "Folder", folderNow.name, House.updown) {
            choice = Choice(
                "Folder",
                Usual.entries.map { usual -> MenuItem(folder.nameOf(usual), usual == folderNow.usual) { if (usual != folderNow.usual) app.changeFolder { it.use(usual) } } } +
                    listOfNotNull(MenuItem("Choose a folder") { app.changeFolder { it.pick() } }, if (folderNow.canOpen) MenuItem("Open folder") { app.changeFolder { it.open() } } else null),
            )
        } else null,
        if (stats != null && (stats.moving || stats.elsewhere > 0)) Setting(
            Part.Downloads, "${if (stats.moving) "Moving" else "In another folder"}: ${stats.elsewhere} ${if (stats.elsewhere == 1) "video" else "videos"}", if (stats.moving) "Stop" else "Move here", null,
        ) { if (stats.moving) app.stopMoving() else app.moveLibrary() } else null,
        pick("Largest episode", SmartPrefs.EPISODE_CHOICES, smart.episodeGb, gigabytes) { app.setSmartPrefs(smart.copy(episodeGb = it)) },
        pick("Largest movie", SmartPrefs.MOVIE_CHOICES, smart.movieGb, gigabytes) { app.setSmartPrefs(smart.copy(movieGb = it)) },
        pick("Best quality", SmartPrefs.HEIGHT_CHOICES, smart.maxHeight, { if (it == 2160) "4K" else "${it}p" }) { app.setSmartPrefs(smart.copy(maxHeight = it)) },
        Setting(Part.Downloads, "Subtitles", languagesLabel(smart.subtitles), House.updown) { languages = true },
        Setting(Part.Player, "Play next episode automatically", if (autoplay) "On" else "Off", null) {
            autoplay = !autoplay
            prefs.autoplayNext = autoplay
        },
        Setting(Part.Player, "Match the film's frame rate", if (matchRate) "On" else "Off", null) {
            matchRate = !matchRate
            prefs.matchRate = matchRate
        },
        Setting(Part.Player, "Decode sound in the app", if (decodeSound) "On" else "Off", null) {
            decodeSound = !decodeSound
            prefs.decodeSound = decodeSound
        },
        Setting(Part.About, "Version", Platform.current.appVersion, null) { },
        Platform.current.licenceNotice?.let { Setting(Part.About, "Licences", null, House.right) { licences = true } },
    )

    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val remote = rememberRemotePlace()
    var here by rememberSaveable { mutableStateOf(Part.Account) }
    val starts = remember { Part.entries.associateWith { FocusRequester() } }
    val places = remember { Part.entries.associateWith { FocusRequester() } }
    // The list with its headings: where each part begins in it.
    val lines = remember(rows.size) { Part.entries.flatMap { part -> listOf<Any>(part) + rows.indices.filter { rows[it].part == part } } }
    // A part stands at the top of the page, with its heading, for as long as the remote is in it.
    val above = with(LocalDensity.current) { 24.dp.roundToPx() }
    val stand = { part: Part, slowly: Boolean ->
        val at = lines.indexOf(part).coerceAtLeast(0)
        scope.launch { if (slowly) list.animateScrollToItem(at, if (at == 0) 0 else above) else list.scrollToItem(at, if (at == 0) 0 else above) }
    }
    val goTo = { part: Part ->
        scope.launch {
            // (Its row can be out of sight, and is not there then.)
            stand(part, false).join()
            withFrameNanos { }
            runCatching { starts.getValue(part).requestFocus() }
        }
        Unit
    }

    Box(Modifier.fillMaxSize()) {
        SmallScene(44.dp, 408.dp, 1.5f)
        Text("StreamDL ${Platform.current.appVersion}", Modifier.padding(start = 142.dp, top = 477.dp), style = MaterialTheme.typography.bodySmall, color = Stage.Mid, maxLines = 1)
        Text("Settings", Modifier.padding(start = TvSide, top = 79.dp), style = MaterialTheme.typography.displayMedium, maxLines = 1)
        Column(Modifier.padding(start = 40.dp, top = 150.dp).width(220.dp).focusProperties { onEnter = { runCatching { places.getValue(here).requestFocus() } } }.focusGroup()) {
            Part.entries.forEach { part ->
                PartLine(part, part == here, Modifier.focusRequester(places.getValue(part)).onFocusChanged {
                    if (it.isFocused) {
                        here = part
                        stand(part, true)
                    }
                }.onPreviewKeyEvent { event ->
                    if (event.key != Key.DirectionRight) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) goTo(part)
                    true
                }) { goTo(part) }
            }
        }
        StandsStill {
            LazyColumn(
                Modifier.padding(start = RowsFrom, top = MenuFoot).width(RowsWide).fillMaxHeight().onPreviewKeyEvent { event ->
                    event.key == Key.DirectionLeft && event.type == KeyEventType.KeyDown && runCatching { places.getValue(here).requestFocus() }.isSuccess
                },
                list, contentPadding = PaddingValues(top = 18.dp, bottom = 40.dp),
            ) {
                itemsIndexed(lines, key = { _, line -> if (line is Part) "part:${line.name}" else "row:$line" }) { i, line ->
                    if (line is Part) RowsHeading(line.label, first = i == 0)
                    else {
                        val row = rows[line as Int]
                        val leads = lines[i - 1] is Part
                        WideRow(
                            row.name, row.value, row.sign,
                            Modifier.remotePlace(remote, row.name, first = i == 1).then(if (leads) Modifier.focusRequester(starts.getValue(row.part)) else Modifier).onFocusChanged {
                                if (!it.hasFocus || here == row.part) return@onFocusChanged
                                here = row.part
                                stand(row.part, true)
                            },
                            onClick = row.run,
                        )
                    }
                }
            }
        }
        TopFade(list, RowsFrom - 30.dp, MenuFoot, RowsWide + 60.dp)
    }
    choice?.let { open ->
        SidePanel(open.title, { choice = null }) {
            open.items.forEach { item ->
                PanelRow(item.label, {
                    choice = null
                    item.run()
                }, chosen = item.chosen)
            }
        }
    }
    if (languages) SubtitlePicker(smart.subtitles, onChange = { app.setSmartPrefs(smart.copy(subtitles = it)) }) { languages = false }
    if (licences) SidePanel("Licences", { licences = false }) {
        Text(Platform.current.licenceNotice.orEmpty(), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = Stage.Read)
        Spacer(Modifier.height(16.dp))
        PanelRow("Close", { licences = false }, begins = true)
    }
}

@Composable
private fun PartLine(part: Part, current: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.fillMaxWidth().height(44.dp).lit(on).clickable(touches, null, role = Role.Tab, onClick = onClick).semantics { selected = current }.padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Icon(part.icon, null, Modifier.size(22.dp), tint = shade(if (current) Stage.Lamp else Stage.Paper.copy(alpha = 0.78f)))
            Text(part.label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (on || current) FontWeight.SemiBold else FontWeight.Medium), color = shade(if (current) Stage.Paper else Stage.Paper.copy(alpha = 0.78f)), maxLines = 1)
        }
    }
}
