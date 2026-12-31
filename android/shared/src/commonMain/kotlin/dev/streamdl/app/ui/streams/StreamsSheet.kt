package dev.streamdl.app.ui.streams

import androidx.compose.runtime.snapshots.Snapshot
import dev.streamdl.app.ui.downloads.downloadActions
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.Sheet
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.closeRoom
import dev.streamdl.app.ui.desk.SideArrows
import dev.streamdl.app.ui.desk.handOverLink
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.player.OtherPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.amberChip
import dev.streamdl.app.player.releasedAt
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.common.AlertDialog
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.Foldable
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.ModalBottomSheet
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenu
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.SheetTop
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.clickableWithMenu
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.isAppPage
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.placeOf
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.sheetHandle
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.episodes.DeviceOffset
import dev.streamdl.app.ui.episodes.releaseDay
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.OpenInNew
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette
import kotlin.coroutines.resume
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The first visible row of the list when the screen was left: its key, index and offset in the viewport. */
private class ScrollAnchor(val key: Any, val index: Int, val offset: Int)

/**
 * The streams of one movie/episode, grouped by addon. A tap on a row plays it, and every row has its
 * own download arrow: the user downloads exactly the stream they picked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamsSheet(app: AppViewModel, vm: StreamsViewModel, onOpenDownloads: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val target = state.target ?: return
    // (Of the downloads only those shown here: the list changes twice a second while one runs.)
    val shownKeys = remember(state.keys) { state.keys.values.toHashSet() }
    val downloads by rememberDownloads(app, shownKeys, target.snapshot) { item ->
        (item.metaId == target.snapshot.metaId && item.videoId == target.snapshot.videoId) || item.streamKey in shownKeys
    }
    val seenKeys by app.streamKeys.collectAsStateWithLifecycle()
    val offlineFiles by app.offlineFiles.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    var starting by remember(target) { mutableStateOf(setOf<String>()) }
    // "Cancel" on the download banner asks first, as in the Downloads tab: it throws the part
    // already downloaded away.

    val snapshot = target.snapshot
    // A stream row and its download are the same thing when their stream keys are equal: that
    // also holds in a new request and after the app was restarted.
    val downloadsByKey = remember(downloads) { downloads.filter { it.streamKey.isNotEmpty() }.associateBy { it.streamKey } }
    val offlineFile = offlineFiles[offlineKey(snapshot.metaId, snapshot.videoId)]
    val doneKeys = remember(state.doneKeys, offlineFile, seenKeys) {
        val seen = offlineFile?.let { seenKeys[it.downloadId] }
        if (seen == null) state.doneKeys else state.doneKeys + seen
    }
    val whichIsHere = remember(offlineFile, state.sections, state.keys, doneKeys) { offlineFile?.let { whichIsHere(it, state.sections, state.keys, doneKeys, target.title) } }
    val queuedForVideo = remember(downloads, snapshot) { downloads.firstOrNull { it.metaId == snapshot.metaId && it.videoId == snapshot.videoId } }

    // The list stays where it was across the trip to the (landscape) player: the place is taken
    // when this screen is left, and put back when it is in front again and after the rotation
    // that follows, until the user scrolls. The place is a row (by key), not a number of pixels:
    // rows have another height in landscape, and banners above come and go.
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val remote = rememberRemotePlace(target.snapshot.videoId, target.snapshot.metaId)
    // Not out yet, and nothing to play (a leaked episode is shown as any other): just that is said.
    val notOut = target.notOut && !state.loading && state.sections.none { s -> s.streams.any { it.source !is StreamSource.External } }
    val sections = remember(notOut, state.sections) { if (notOut) emptyList() else if (onTv) state.sections.pagesLast() else state.sections }
    val choices = remember(sections, state.loading) { addonChoices(sections, state.loading) }
    // An addon that turned out to have nothing has no button any more.
    val chosen = state.addon?.takeIf { key -> choices.any { it.key == key && it.enabled } }
    var anchor by remember(target) { mutableStateOf<ScrollAnchor?>(null) }
    var front by remember { mutableStateOf(true) }
    var wasFull by remember(target) { mutableStateOf(false) }
    LifecycleResumeEffect(target) {
        front = true
        onPauseOrDispose {
            front = false
            // Not the row of addons: it is always there.
            anchor = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key != CHOICES }?.let { ScrollAnchor(it.key, it.index, it.offset) }
        }
    }
    val orientation = windowDp().landscape
    LaunchedEffect(listState, front, orientation) {
        val place = anchor
        if (!front || place == null) return@LaunchedEffect
        // After the new layout (the rotation back to portrait) has been measured.
        withFrameNanos { }
        val now = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == place.key }
        if (now != null) {
            if (now.offset != place.offset) listState.scrollBy((now.offset - place.offset).toFloat())
        } else {
            listState.scrollToItem(place.index, -place.offset)
        }
    }
    LaunchedEffect(listState) {
        // Only a finger on the list ends it (the corrections above are not drags).
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) anchor = null }
    }

    val playStream = { stream: StreamItem ->
        val source = stream.source
        if (source is StreamSource.External) {
            if (!uriHandler.openOutside(source.url)) vm.notice("No app can open this link")
            // A page of this app: not behind the sheet.
            else if (isAppPage(source.url)) vm.close()
        } else {
            vm.play(stream)
        }
    }
    val fetchStream = { stream: StreamItem, arrow: ArrowState, item: DownloadItem? ->
        when (arrow) {
            is ArrowState.Idle -> {
                starting = starting + stream.id
                app.startDownload(stream, snapshot) { error ->
                    starting = starting - stream.id
                    if (error != null) vm.notice(error)
                }
            }
            else -> if (item != null) app.pressDownload(item.id)
        }
    }
    val browseAddons = {
        vm.close()
        AppLinks.browseAddons(Provides.Streams)
    }

    OnDeskKey(DeskKeys.refresh) { if (!state.loading) vm.reload() }
    Sheet(onClose = vm::close, side = true, top = !onTv) {
        if (onTv) {
            val shown = sections.filter { chosen == null || it.key == chosen }
            var order by remember { mutableStateOf(OrderStore.order) }
            val looks = remember(target) { Looks(target.title) }
            val all by produceState(emptyList<PanelRow>(), looks, sections, chosen, order) { value = looks.parts(sections, chosen, order, named = true).flatMap { it.rows } }
            // What has to be fetched first waits behind one line. (Not what the remote is on: it would go from under it.)
            val (rows, rest) = remember(all, state.keys, state.lastKey, doneKeys, downloadsByKey.keys) {
                val here = Snapshot.withoutReadObservation { remote.key }
                all.folded({ it.look.ready }) { row -> "s:${row.key}" == here || state.keys[row.stream.id].let { !it.isNullOrEmpty() && (it == state.lastKey || it in doneKeys || it in downloadsByKey) } }
            }
            val failure = if (chosen == null) commonFailure(sections) else shown.firstOrNull()?.error
            val none = if (shown.any { it.streams.isNotEmpty() } || (state.loading && failure == null) || notOut && state.loading) null else NoVersions(
                if (notOut) "Not out yet" else if (failure != null && chosen != null) "No answer" else "No versions found", failure?.let(::asSentence) ?: "None of your addons has it.".takeIf { !notOut },
                if (notOut) emptyList() else listOfNotNull(if (sections.any { it.error != null }) "Try again" to vm::reload else null, "Browse addons" to browseAddons),
            )
            TvVersions(
                if (notOut) "Not out yet" else "Choose a version", choices, chosen,
                onChoose = { key ->
                    vm.choose(key)
                    anchor = null
                    scope.launch { listState.scrollToItem(0) }
                },
                notice = state.notice?.let(::asSentence),
                note = if (offlineFile != null) VersionNote(
                    null, House.check, "Downloaded", whichIsHere ?: "Plays without a connection",
                    onClick = { PlayerLauncher.play(PlayRequest(url = offlineFile.filePath, title = target.title, subtitle = target.subtitle, kind = snapshot.kind, metaId = snapshot.metaId, videoId = snapshot.videoId, poster = snapshot.poster, season = snapshot.season, episode = snapshot.episode)) },
                    actions = emptyList(),
                ) else queuedForVideo?.let { item ->
                    val failed = item.state == DownloadState.FAILED
                    val part = "${(item.progress * 100).toInt()}%"
                    VersionNote(
                        part.takeIf { item.state == DownloadState.DOWNLOADING || item.state == DownloadState.PAUSED }, if (failed) House.warning else House.clock,
                        when (item.state) {
                            DownloadState.DOWNLOADING -> "Downloading"
                            DownloadState.PAUSED -> "Download paused"
                            DownloadState.FAILED -> "Download failed"
                            else -> "Waiting to download"
                        },
                        item.error?.takeIf { failed || Torrents.gate.enabled }?.let(::asSentence) ?: "Press OK for more",
                        onClick = null,
                        actions = if (failed) listOf(RowAction("Try again", icon = House.retry) { app.retry(item.id) }, RowAction("Remove", icon = House.trash) { app.cancel(item.id) })
                        else downloadActions(app, item) + RowAction("Show the downloads", icon = House.download, run = onOpenDownloads),
                    )
                },
                none = none, rows = rows, rest = rest, order = order.takeIf { sections.any { it.streams.size > 1 } },
                onOrder = {
                    order = it
                    OrderStore.order = it
                    scope.launch { listState.scrollToItem(0) }
                },
                versionOf = { row ->
                    val stream = row.stream
                    val streamKey = state.keys[stream.id].orEmpty()
                    val item = if (streamKey.isEmpty()) null else downloadsByKey[streamKey]
                    val arrow = arrowState(item, done = streamKey.isNotEmpty() && streamKey in doneKeys, starting = stream.id in starting)
                    val resolving = state.resolvingId == stream.id
                    val taken = offlineFile != null || (queuedForVideo != null && queuedForVideo.state != DownloadState.FAILED)
                    Version(
                        stream, row.look, row.addon.orEmpty(), remember(stream) { wordsOf(stream) }, arrow, downloads = !target.channel,
                        whyNot = if (taken) "This video is already downloaded or in the queue" else if (!stream.downloadable) "This stream can only be played" else null,
                        last = streamKey.isNotEmpty() && streamKey == state.lastKey && (state.lastSource == null || state.lastSource == stream.source), resolving = resolving,
                        onPlay = { if (resolving) vm.cancelPlay() else playStream(stream) }, onDownload = { fetchStream(stream, arrow, item) }, choices = downloadActions(app, item),
                        elsewhere = OtherPlayer.labelFor(stream)?.let { RowAction(it, icon = House.external) { vm.openElsewhere(stream) } },
                        onRest = { vm.rest(stream) },
                    )
                },
                asking = if (!state.loading) null else if (rows.isEmpty()) "Asking your addons" else "Waiting for more addons", list = listState, remote = remote,
                // What plays here: a television has no browser for the pages some addons lead to.
                first = rows.firstOrNull { it.stream.playsHere }?.let { "s:${it.key}" },
            )
            return@Sheet
        }
        // With a row of addons the sheet keeps its full height, also for one with few streams: the
        // buttons must not move away under the finger, nor the streams when only one addon has any in the end. (The buttons of an episode that is not out go when all have answered.)
        if (choices.isNotEmpty() && !target.notOut) wasFull = true
        // Read before the finger is there: an addon can have hundreds.
        val reader = remember(target) { Looks(target.title) }
        val looks by produceState(emptyMap<String, PanelRow>(), reader, sections) { value = reader.parts(sections, null, StreamOrder.Addons).flatMap { it.rows }.associateBy { it.key } }
        LazyColumn((if (choices.isEmpty() && !target.notOut && !wasFull) Modifier.fillMaxWidth() else Modifier.fillMaxSize()).scrolls(listState), state = listState, contentPadding = PaddingValues(bottom = 28.dp)) {
            item(key = "header") {
                // The page of a film or a channel has just shown its picture and what it is about.
                if (snapshot.episode != null && !target.channel) EpisodeHeader(target) else Column(Modifier.padding(start = 20.dp, end = 20.dp + closeRoom())) {
                    Text(target.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!target.subtitle.isNullOrBlank()) {
                        Text(target.subtitle, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val notice = state.notice
            if (choices.isNotEmpty() || notice != null) {
                // They stay in sight: an addon can have hundreds of streams, and what went wrong
                // is said where the finger is.
                stickyHeader(key = CHOICES) {
                    Column(
                        Modifier.fillMaxWidth().background(Palette.Night).drawWithContent {
                            drawContent()
                            // Where rows run under it.
                            if (listState.firstVisibleItemIndex > 0) drawRect(Palette.Line, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx()))
                        },
                    ) {
                        if (choices.isNotEmpty()) {
                            AddonChoices(choices, chosen) { key ->
                                vm.choose(key)
                                anchor = null
                                // From the first stream of what is shown now.
                                if (listState.firstVisibleItemIndex > 0) scope.launch { listState.scrollToItem(1) }
                            }
                        }
                        if (notice != null) {
                            Banner(text = asSentence(notice), color = Palette.Rose, actionIcon = Icons.Rounded.Close, actionLabel = "Dismiss", onAction = { vm.notice(null) })
                        }
                    }
                }
            }
            if (offlineFile != null) {
                item(key = "offline") {
                    Banner(
                        text = if (whichIsHere == null) "Downloaded" else "Downloaded: $whichIsHere",
                        color = Palette.Mint,
                        actionIcon = Icons.Rounded.PlayArrow,
                        actionLabel = "Play download",
                        onAction = {
                            PlayerLauncher.play(
                                PlayRequest(
                                    url = offlineFile.filePath, title = target.title, subtitle = target.subtitle,
                                    kind = snapshot.kind, metaId = snapshot.metaId, videoId = snapshot.videoId,
                                    poster = snapshot.poster, season = snapshot.season, episode = snapshot.episode,
                                ),
                            )
                        },
                    )
                }
            } else if (queuedForVideo != null) {
                item(key = "queued") {
                    val failed = queuedForVideo.state == DownloadState.FAILED
                    val text = when (queuedForVideo.state) {
                        DownloadState.DOWNLOADING -> "Downloading: ${(queuedForVideo.progress * 100).toInt()}%"
                        DownloadState.PAUSED -> "Download paused at ${(queuedForVideo.progress * 100).toInt()}%"
                        DownloadState.FAILED -> "Download failed: ${asSentence(queuedForVideo.error ?: "see Downloads")}"
                        // A torrent the app fetches itself can wait for long: for Wi-Fi, for people who share it.
                        else -> queuedForVideo.error?.takeIf { Torrents.gate.enabled }?.let(::asSentence) ?: "Waiting to download"
                    }
                    ActionBanner(
                        text = text,
                        color = if (failed) Palette.Rose else Palette.Amber,
                        actions = if (failed) {
                            listOf("Retry" to { app.retry(queuedForVideo.id) }, "Remove" to { app.cancel(queuedForVideo.id) })
                        } else {
                            listOf("View" to onOpenDownloads, "Cancel" to { app.askCancel(queuedForVideo) })
                        },
                    )
                }
            }
            if (sections.isEmpty() && state.loading) {
                item(key = "loading") { LoadingLine("Asking your addons") }
            }
            if (chosen == null && !state.loading && sections.none { it.streams.isNotEmpty() } && state.notice == null) {
                item(key = "none") {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
                        val failure = commonFailure(sections)
                        Text(if (notOut) "Not out yet" else "No streams found", style = MaterialTheme.typography.titleMedium)
                        if (failure != null) Text(asSentence(failure), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 4.dp))
                        if (!notOut) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            if (sections.any { it.error != null }) TextButton(onClick = vm::reload, contentPadding = PaddingValues(horizontal = if (onTv) 12.dp else 0.dp)) { Text("Retry") }
                            TextButton(onClick = {
                                vm.close()
                                AppLinks.browseAddons(Provides.Streams)
                            }, contentPadding = PaddingValues(horizontal = if (onTv) 12.dp else 0.dp)) { Text("Browse addons") }
                        }
                    }
                }
            }
            sections.forEach { section ->
                val streams = section.streams
                if (chosen == null) {
                    // Finished addons without streams stay out of the way. Why one failed is
                    // said behind its button.
                    if (!section.pending && streams.isEmpty()) return@forEach
                    item(key = "h:${section.key}", contentType = "addon") {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (onTv) section.addonName else section.addonName.uppercase(), style = if (onTv) MaterialTheme.typography.titleMedium else Overline, color = if (onTv) Palette.Text else Palette.Amber, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (section.pending) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp), color = Palette.TextFaint)
                            } else if (streams.isNotEmpty()) {
                                Text(streams.size.toString(), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                            }
                        }
                    }
                } else {
                    // Its name is on the button above.
                    if (section.key != chosen) return@forEach
                    if (section.pending && streams.isEmpty()) item(key = "w:${section.key}") { LoadingLine("Asking ${section.addonName}") }
                }
                section.error?.takeIf { chosen != null }?.let { error ->
                    item(key = "e:${section.key}", contentType = "error") {
                        // The addon could not be asked (no connection, a timeout): asked again here,
                        // without closing the sheet.
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                asSentence(error), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                                modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                            )
                            // Only when that can help: the page of an addon that is offline does not open either.
                            val refused = section.group?.refused == true
                            val setUp by produceState<String?>(null, section.addonUrl, refused) { value = if (refused) configurePage(section.addonUrl) else null }
                            setUp?.let { page ->
                                // (The address can hold the user's keys: it is not named.)
                                TextButton(onClick = { if (!uriHandler.openOutside(page)) vm.notice("No browser can open the page of ${section.addonName}") }) { Text("Configure") }
                            }
                            TextButton(onClick = vm::reload, enabled = !state.loading) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Retry")
                            }
                        }
                    }
                }
                items(streams, key = { "s:${section.key}:${it.id}" }, contentType = { "stream" }) { stream ->
                    val streamKey = state.keys[stream.id].orEmpty()
                    val item = if (streamKey.isEmpty()) null else downloadsByKey[streamKey]
                    val arrow = arrowState(
                        item = item,
                        done = streamKey.isNotEmpty() && streamKey in doneKeys,
                        starting = stream.id in starting,
                    )
                    StreamRow(
                        stream = stream,
                        look = looks["${section.key}:${stream.id}"]?.takeIf { it.stream == stream }?.look ?: remember(stream) { lookOf(stream, section.addonName, target.title) },
                        arrow = arrow,
                        offersDownload = !target.channel,
                        // This video is downloaded, or in the queue, with another stream: the
                        // other arrows are dimmed (a tap would only be refused). Not when that one
                        // failed: any stream can take its place.
                        blocked = arrow is ArrowState.Idle && (offlineFile != null || (queuedForVideo != null && queuedForVideo.state != DownloadState.FAILED)),
                        lastPlayed = streamKey.isNotEmpty() && streamKey == state.lastKey && (state.lastSource == null || state.lastSource == stream.source),
                        resolving = state.resolvingId == stream.id,
                        onPlay = { playStream(stream) },
                        onCancelPlay = vm::cancelPlay,
                        menu = rememberRowMenu(listOfNotNull(OtherPlayer.labelFor(stream)?.let { RowAction(it) { vm.openElsewhere(stream) } })),
                        onDownload = { fetchStream(stream, arrow, item) },
                        downloadMenu = downloadActions(app, item),
                    )
                }
            }
            // Only links to other apps and pages, or only what this app cannot open.
            if (chosen == null && !state.loading && sections.any { it.streams.isNotEmpty() } && sections.none { s -> s.streams.any { it.playable } }) {
                item(key = "elsewhere") {
                    TextButton(
                        onClick = {
                            vm.close()
                            AppLinks.browseAddons(Provides.Streams)
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    ) { Text("Browse addons") }
                }
            }
            if (state.loading && sections.isNotEmpty() && sections.none { it.pending }) {
                item(key = "more") { LoadingLine("Waiting for more addons") }
            }
        }
    }
}

private const val CHOICES = "addons"

/** "1080p, Blu-ray, 2.1 GB": which one the [file] on the device is, by its stream, if that is listed, or else by its name. Null: neither says anything. */
internal fun whichIsHere(file: OfflineFile, sections: List<StreamSection>, keys: Map<String, String>, done: Set<String>, title: String): String? {
    val look = sections.firstNotNullOfOrNull { section -> section.streams.firstOrNull { stream -> keys[stream.id].let { !it.isNullOrEmpty() && it in done } }?.let { lookOf(it, section.addonName, title) } }
        ?: lookOf(asStream(file.filePath.substringAfterLast('/').substringBeforeLast('.'), file.sizeBytes), "", title)
    val size = file.sizeBytes.takeIf { it > 0 }?.let(::formatBytes) ?: look.size
    return listOfNotNull(look.quality.ifEmpty { null }, look.kind.takeIf { look.known && it != look.quality }, size).joinToString(", ").ifEmpty { null }
}

/** Where the installed addon at [addonUrl] is set up; null: there is nothing to set up. */
internal suspend fun configurePage(addonUrl: String): String? = try {
    val core = CoreProvider.await()
    withContext(ioDispatcher) { core.addons().firstOrNull { it.transportUrl == addonUrl }?.configureUrl }
} catch (t: Throwable) {
    if (t is CancellationException) throw t
    null
}

/** What an episode looks like and is about, above its streams: low, so that they are in sight at once. */
@Composable
private fun EpisodeHeader(target: StreamsTarget) {
    val episode = target.snapshot
    val code = episodeCode(episode.season, episode.episode)
    val instead = episode.background ?: episode.poster
    var picture by remember(target) { mutableStateOf(imageModel(episode.episodeThumbnail) != null || imageModel(instead) != null) }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.padding(end = closeRoom()), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picture) EpisodeArtwork(
                episode.episodeThumbnail, instead, target.title,
                Modifier.width(if (windowDp().width >= 520) 160.dp else 112.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small),
                showTitle = false, onNothing = { picture = false },
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(target.title, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(episode.episodeTitle?.takeIf { it.isNotBlank() } ?: code.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val now = remember(target) { Clock.System.now() }
                val day = releasedAt(target.released)?.let { (if (it > now) "Out " else "") + releaseDay(it, now, DeviceOffset) }
                Text(
                    listOfNotNull(code, day).joinToString("  ·  "),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
            }
        }
        val about = episode.episodeOverview?.takeIf { it.isNotBlank() } ?: episode.description
        if (!about.isNullOrBlank()) {
            var expanded by rememberSaveable(episode.videoId) { mutableStateOf(false) }
            Foldable(about, MaterialTheme.typography.bodySmall, lines = 2, expanded) { expanded = !expanded }
        }
    }
}

/** "All", and a button for each addon: the list shows the streams of the chosen one alone. */
@Composable
private fun AddonChoices(choices: List<AddonChoice>, chosen: String?, onChoose: (String?) -> Unit) {
    val scroll = rememberScrollState()
    SideArrows(scroll, pictures = null, Modifier.fillMaxWidth()) { row -> Row(
        row.fillMaxWidth().background(Palette.Night).horizontalScroll(scroll).selectableGroup().padding(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { choice ->
            FilterChip(
                selected = choice.key == chosen,
                onClick = { onChoose(choice.key) },
                enabled = choice.enabled,
                label = { Text(listOfNotNull(choice.label, choice.count?.toString()).joinToString("\u00A0\u00A0"), maxLines = 1) },
                trailingIcon = when {
                    choice.pending -> ({ CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(12.dp), color = LocalContentColor.current) })
                    choice.failed -> ({ Icon(Icons.Rounded.Refresh, contentDescription = "No answer", modifier = Modifier.size(14.dp)) })
                    else -> null
                },
                colors = amberChip(),
            )
        }
    } }
}

/**
 * A banner with text buttons (the download of this video: View, Cancel, Retry, Remove): beside
 * a short text, under a long one (a failure explained) so that it keeps the full width.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionBanner(text: String, color: Color, actions: List<Pair<String, () -> Unit>>) {
    val box = Modifier
        .padding(horizontal = 16.dp, vertical = 6.dp)
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
        .background(color.copy(alpha = 0.12f))
    val buttons = @Composable {
        actions.forEach { (label, onClick) ->
            TextButton(onClick = onClick) { Text(label, color = color, fontWeight = FontWeight.SemiBold) }
        }
    }
    if (text.length <= 32) {
        Row(box.padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
            buttons()
        }
    } else {
        Column(box.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 2.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(end = 8.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { buttons() }
        }
    }
}

@Composable
private fun LoadingLine(text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
    }
}

@Composable
private fun Banner(
    text: String,
    color: Color,
    actionIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(color.copy(alpha = 0.12f))
            .then(if (onAction != null) Modifier.clickable(onClick = onAction) else Modifier)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        if (actionIcon != null && onAction != null) {
            IconButton(onClick = onAction) { Icon(actionIcon, contentDescription = actionLabel, tint = color) }
        }
    }
}

/** How sharp it is, what kind of copy and how large; then what is spoken in it, and what its addon wrote. */
@Composable
private fun StreamRow(
    stream: StreamItem,
    look: StreamLook,
    arrow: ArrowState,
    resolving: Boolean,
    onPlay: () -> Unit,
    onCancelPlay: () -> Unit,
    onDownload: () -> Unit,
    /** Long press: "Open in another app". */
    menu: RowMenu,
    /** Long press on the arrow. */
    downloadMenu: List<RowAction>,
    /** Another stream of this video is downloaded or queued: the arrow is dimmed and does nothing. */
    blocked: Boolean = false,
    /** The stream this video was last played with (what Resume starts). */
    lastPlayed: Boolean = false,
    /** Not for a live channel. */
    offersDownload: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val external = stream.source is StreamSource.External
    val canPlay = stream.playable || external
    val words = remember(stream) { wordsOf(stream) }
    val color = if (canPlay) Palette.Text else Palette.TextFaint
    Row(
        modifier
            .fillMaxWidth()
            .clickableWithMenu(menu, enabled = canPlay, onClickLabel = if (resolving) "Stop loading" else words.play, role = Role.Button, onClick = if (resolving) onCancelPlay else onPlay)
            .then(if (external) Modifier.handOverLink() else Modifier)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowMenuPopup(menu)
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            if (lastPlayed) Tag("Last played", Palette.Amber, Modifier.padding(bottom = 4.dp))
            Row {
                // (It grows with the size of the text.)
                if (look.quality.isNotEmpty()) Text(
                    look.quality, style = MaterialTheme.typography.titleSmall, fontWeight = if (look.sharp) FontWeight.ExtraBold else FontWeight.Medium, color = if (look.sharp) color else Palette.TextDim,
                    maxLines = 1, softWrap = false, modifier = Modifier.width(60.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
                )
                Column(Modifier.weight(1f)) {
                    Text(look.kind, style = MaterialTheme.typography.titleSmall, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // What streams are compared by.
                    if (look.size != null || look.ready == true || look.seeders != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val figures = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                        look.size?.let { Text(it, style = figures, color = color, maxLines = 1) }
                        if (look.ready == true) Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(House.bolt, contentDescription = null, tint = Palette.Mint, modifier = Modifier.size(14.dp))
                            Text("Ready", style = figures, color = Palette.Mint, maxLines = 1)
                        } else look.seeders?.let { Text(if (it == 1) "1 seeder" else "$it seeders", style = figures, color = Palette.TextDim, maxLines = 1) }
                    }
                    look.under?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    val more = listOfNotNull(look.written.ifEmpty { null }, if (stream.source is StreamSource.Torrent && !stream.downloadable) Torrents.gate.whyNot else null).joinToString("\n")
                    if (more.isNotEmpty()) Text(more, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, modifier = Modifier.padding(top = 2.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // One place at the end, always of the same width: that the row is starting, that it leads
        // out of the app, or its download.
        when {
            resolving -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp).semantics { contentDescription = "Loading ${words.spoken}" }, color = Palette.Amber)
            }
            external -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = words.play, tint = Palette.TextDim, modifier = Modifier.size(20.dp))
            }
            offersDownload -> DownloadArrow(
                arrow, words.spoken, enabled = stream.downloadable && !blocked, onClick = onDownload, menu = rememberRowMenu(downloadMenu),
                whyNot = when {
                    blocked -> "This video is already downloaded or in the queue"
                    stream.playable && !stream.downloadable -> "This stream can only be played"
                    else -> null
                },
            )
            else -> Spacer(Modifier.width(48.dp))
        }
    }
}

/** What a screen reader calls a row by. */
internal class StreamWords(
    /** The name and the first line of the description (usually the release), so that rows can be told apart. */
    val spoken: String,
    val play: String,
)

private fun wordsOf(stream: StreamItem): StreamWords {
    val source = stream.source
    val name = stream.name?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    val spoken = listOfNotNull(name.joinToString(" ").ifEmpty { null }, stream.description?.lines()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }).joinToString(", ").ifBlank { "this stream" }
    return StreamWords(spoken, play = if (source is StreamSource.External) "Open ${placeOf(source.url)}: $spoken" else "Play $spoken")
}

/** A line of an addon's description with the file's size or its seeders ("👤 12 💾 1.4 GB ⚙️ Example"). */
private val FACTS_LINE = Regex("💾|👤|\\b\\d+(?:[.,]\\d+)?\\s?(?:[KMGT]i?B)\\b|\\bseed", RegexOption.IGNORE_CASE)

/**
 * An addon's description in two parts: the names (release, file) and, from the first line with
 * the size or the seeders on, the facts (with a languages line that may follow them). With no
 * such line, the last of several lines counts as the facts.
 */
internal fun splitDescription(description: String): Pair<String, String> {
    val lines = description.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.size < 2) return description to ""
    val at = lines.indexOfFirst { FACTS_LINE.containsMatchIn(it) }.takeIf { it > 0 } ?: (lines.size - 1)
    return lines.subList(0, at).joinToString("\n") to lines.subList(at, lines.size).joinToString("\n")
}

/** An addon's error as the core gives it ("there is no network connection") as a sentence. */
internal fun asSentence(text: String): String {
    val t = text.trim().replaceFirstChar { it.uppercaseChar() }
    return if (t.isEmpty() || t.last() in ".!?") t else "$t."
}
