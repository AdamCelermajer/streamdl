package dev.streamdl.app.ui.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.ModalBottomSheet
import dev.streamdl.app.ui.common.OutlinedButton
import dev.streamdl.app.ui.common.SheetTop
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.sheetHandle
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Sheet
import dev.streamdl.app.ui.desk.closeRoom
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.settings.WordOnly
import dev.streamdl.app.ui.theme.Palette

/**
 * One addon, as its maker describes it, with the buttons to install it. Opened by a `stremio://`
 * link, by a tap in the list of addons, and when an install has something to ask. Nothing is
 * installed before a button here is pressed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonSheet(app: AppViewModel, vm: AddonsViewModel) {
    val sheet by vm.sheet.collectAsStateWithLifecycle()
    val state = sheet ?: return
    val user by app.user.collectAsStateWithLifecycle()
    Sheet(onClose = vm::close) {
        // The buttons stay in sight under a long text. Not in a low window (a phone on its side):
        // there they are at its end, or nothing of the text would be left.
        val pinned = windowDp().height >= 480
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth().then(if (pinned) Modifier else Modifier.verticalScroll(scroll)).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Column(
                Modifier.fillMaxWidth().then(if (pinned) Modifier.weight(1f, fill = false).scrolls(scroll).verticalScroll(scroll) else Modifier),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val addon = state.addon
                if (addon != null) {
                    About(addon, installed = state.choice == SheetChoice.Installed || state.choice == SheetChoice.Update)
                    // Before the description: that can be long, and this is what the buttons ask.
                    Question(state, vm)
                    addon.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim) }
                    Notice(state)
                } else {
                    Column(Modifier.padding(end = closeRoom()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(if (state.error != null) "This addon could not be opened" else "Opening the addon", style = MaterialTheme.typography.titleLarge)
                        Text(state.host, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                    }
                }
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Rose, modifier = Modifier.padding(top = 12.dp)) }
            SheetButtons(state, vm, Modifier.padding(top = 16.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(addon: Addon, installed: Boolean) {
    Row(Modifier.padding(end = closeRoom()), verticalAlignment = Alignment.Top) {
        AddonPicture(addon, 64)
        Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(addon.name, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            // Its end says whose addon this is: that is never cut off.
            if (addon.host.length > 60) Text(addon.host, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            else Text(addon.host, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
        }
    }
    if (LocalDesk.current != null) AddonFacts(addon, Palette.TextDim, MaterialTheme.typography.bodyMedium)
    else addon.summary()?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim) }
    if (installed || addon.official || addon.adult || addon.notEncrypted) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (installed) Tag("Installed", Palette.Mint)
        if (addon.official) Tag("Official", Palette.Mint)
        if (addon.adult) Tag("For adults", Palette.Rose)
        // (The host says so: Rust's `host_label`.)
        if (addon.notEncrypted) Tag("Not encrypted", Palette.Rose)
    }
}

/** What the user has to know, or to choose, before pressing a button. */
@Composable
private fun Question(state: AddonSheetState, vm: AddonsViewModel) {
    val addon = state.addon ?: return
    val note = @Composable { text: String -> Text(text, style = MaterialTheme.typography.bodyMedium) }
    when (val choice = state.choice) {
        SheetChoice.ConfigureFirst ->
            if (addon.iptv) note("Press Configure and enter the login of your provider.")
            else if (addon.configureUrl == null) note("This addon cannot be set up here.")
            else note("Set it up first: Configure opens its page. Then press Install there.")
        SheetChoice.Update -> note("You have an older version.")
        is SheetChoice.ReplaceOrAdd -> {
            val first = choice.copies.first()
            note(
                when {
                    choice.replaceFirst && first.name == addon.name -> "You already have this addon, with other settings."
                    choice.replaceFirst -> "You already have ${first.name}, with other settings."
                    else -> "You already have ${first.name} from ${first.host}. This one is from another address."
                },
            )
            if (choice.copies.size > 1) Copies(choice.copies, state, vm)
        }
        else -> Unit
    }
}

@Composable
private fun Notice(state: AddonSheetState) {
    val addon = state.addon ?: return
    if (state.choice != null && state.choice != SheetChoice.Installed && !addon.official) {
        Text(
            "Made by someone else. It can see which titles you open.",
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
        )
    }
}

/** The addon is installed more than once: which one is to be replaced. */
@Composable
private fun Copies(copies: List<Addon>, state: AddonSheetState, vm: AddonsViewModel) {
    val installed by vm.installed.collectAsStateWithLifecycle()
    Column(Modifier.selectableGroup()) {
        Text("Replace which one?", style = MaterialTheme.typography.titleSmall)
        copies.forEach { copy ->
            Row(
                Modifier.fillMaxWidth().selectable(selected = state.replace == copy.transportUrl, enabled = !state.working, role = Role.RadioButton) { vm.chooseCopy(copy) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(selected = state.replace == copy.transportUrl, onClick = null)
                Column {
                    Text(copy.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // Two copies can have the same name and host; their settings are secret. Their
                    // place in Settings tells them apart.
                    val place = installed.indexOfFirst { it.transportUrl == copy.transportUrl } + 1
                    Text(copy.host, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                    if (place > 0) Text("Number $place in your list", style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetButtons(state: AddonSheetState, vm: AddonsViewModel, modifier: Modifier) {
    val browser = LocalUriHandler.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val addon = state.addon
    val idle = !state.working && addon?.transportUrl !in busy
    val configure: @Composable (Boolean) -> Unit = { main ->
        if (addon?.configureUrl != null) SheetButton("Configure", if (main) Weight.Main else Weight.Quiet, idle) { vm.configure(addon, browser) }
    }
    val install: @Composable (String, Boolean, Boolean) -> Unit = { label, replace, main ->
        SheetButton(label, if (main) Weight.Main else Weight.Other, idle, busy = state.working && main) { vm.install(replace) }
    }
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(if (LocalDesk.current == null) 10.dp else 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        when (val choice = state.choice) {
            null -> if (state.error == null) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(vertical = 14.dp).size(20.dp))
            } else {
                if (state.canRetry) SheetButton("Try again", Weight.Main, onClick = vm::retry)
                Close(vm::close)
            }
            SheetChoice.Install -> {
                install("Install", false, true)
                configure(false)
            }
            SheetChoice.Update -> {
                install("Update", false, true)
                configure(false)
            }
            SheetChoice.ConfigureFirst -> {
                configure(true)
                Close(vm::close)
            }
            is SheetChoice.ReplaceOrAdd -> {
                if (choice.replaceFirst) install("Replace", true, true)
                install("Keep both", false, !choice.replaceFirst)
                if (!choice.replaceFirst) install("Replace", true, false)
            }
            SheetChoice.Installed -> {
                configure(true)
                if (addon?.`protected` == false) SheetButton("Remove", Weight.Quiet, idle, danger = true) { vm.askRemove(addon) }
                Close(vm::close)
            }
        }
    }
}

private enum class Weight { Main, Other, Quiet }

@Composable
private fun SheetButton(text: String, weight: Weight, enabled: Boolean = true, busy: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    if (LocalDesk.current != null) {
        if (weight == Weight.Quiet) WordOnly(text, enabled = enabled, color = if (danger) Palette.Rose else Palette.Text, onClick = onClick)
        else DeskButton(text, Modifier.height(44.dp), main = weight == Weight.Main, enabled = enabled || busy, busy = busy, onClick = onClick)
        return
    }
    val content: @Composable RowScope.() -> Unit = {
        if (busy) {
            CircularProgressIndicator(strokeWidth = 2.dp, color = LocalContentColor.current, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = if (danger) Palette.Rose else Color.Unspecified)
    }
    when (weight) {
        Weight.Main -> Button(onClick, enabled = enabled, content = content)
        Weight.Other -> OutlinedButton(onClick, enabled = enabled, content = content)
        Weight.Quiet -> TextButton(onClick, enabled = enabled, content = content)
    }
}

/** An addon's picture, whole (they are often wide word marks), or its first letter. */
@Composable
fun AddonPicture(addon: Addon, size: Int) {
    if (LocalDesk.current != null && addon.logo.isNullOrBlank()) return Box(Modifier.size(size.dp).clip(MaterialTheme.shapes.small).background(Palette.SlateHigh), contentAlignment = Alignment.Center) {
        Text(addon.name.take(1).uppercase(), style = DeskText.Page.copy(fontSize = (size * 0.55f).sp, lineHeight = (size * 0.55f).sp), color = Palette.TextDim)
    }
    Artwork(
        addon.logo, addon.name.take(1), Modifier.size(size.dp).clip(MaterialTheme.shapes.small),
        contentScale = ContentScale.Fit, imagePadding = (size / 13).dp,
    )
}

/** Not where the sheet has a cross of its own. */
@Composable
private fun Close(onClose: () -> Unit) {
    if (closeRoom() == 0.dp) SheetButton("Close", Weight.Quiet, onClick = onClose)
}
