package dev.streamdl.app.ui.addons

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.IptvLogin
import dev.streamdl.app.bridge.IptvState
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.account.AccountField
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Sheet
import dev.streamdl.app.ui.desk.closeRoom
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.settings.SwitchRow
import dev.streamdl.app.ui.settings.Switched
import dev.streamdl.app.ui.settings.WordOnly
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.tv.PanelRow
import dev.streamdl.app.ui.tv.SidePanel

/** What is typed in the form, and what can be done with it. */
private class IptvFields(server: MutableState<String>, user: MutableState<String>, password: MutableState<String>, adult: MutableState<Boolean>, val save: () -> Unit) {
    var server by server
    var user by user
    var password by password
    var adult by adult
    val ready: Boolean get() = isWholeLogin(server, user, password)
}

/**
 * The IPTV subscription: its login, and what came of it. It takes the place of the configure page that other addons
 * have on the internet: this addon's server is the app itself.
 */
@Composable
internal fun IptvSheet(app: AppViewModel, vm: AddonsViewModel) {
    val shown by vm.iptv.collectAsStateWithLifecycle()
    val form = shown ?: return
    val state by vm.iptvState.collectAsStateWithLifecycle()
    val signedIn = app.user.collectAsStateWithLifecycle().value != null
    key(form.addon?.transportUrl) {
        val server = rememberSaveable { mutableStateOf(form.login?.server.orEmpty()) }
        val user = rememberSaveable { mutableStateOf(form.login?.user.orEmpty()) }
        // (Not saved with the page: it would be on the disk.)
        val password = remember { mutableStateOf(form.login?.password.orEmpty()) }
        val adult = rememberSaveable { mutableStateOf(form.login?.adult == true) }
        val focus = LocalFocusManager.current
        val fields = IptvFields(server, user, password, adult) {
            focus.clearFocus()
            vm.saveIptv(IptvLogin(server.value.trim(), user.value.trim(), password.value.trim(), adult.value))
        }
        if (onTv) OnTv(form, fields, state, signedIn, vm) else OnSheet(form, fields, state, signedIn, vm)
    }
}

/** What it is for, before it is configured. */
private fun about(signedIn: Boolean): String =
    if (!signedIn) "The login your IPTV provider gave you."
    else if (onTv) "The login your IPTV provider gave you. If you configure it on your phone or computer, it comes here with your account."
    else "The login your IPTV provider gave you. It is kept in your Stremio account with your addons, so your other devices have it too."

@Composable
private fun OnSheet(form: IptvForm, fields: IptvFields, state: IptvState?, signedIn: Boolean, vm: AddonsViewModel) = Sheet(vm::closeIptv) {
    val desk = LocalDesk.current != null
    val body = if (desk) DeskText.Body else MaterialTheme.typography.bodyMedium
    // (A switch of a phone has its own room at its sides.)
    val side = if (desk) 0.dp else 16.dp
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(start = 24.dp - side, end = 24.dp - side, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.padding(start = side, end = side + closeRoom()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("IPTV", style = if (desk) DeskText.Head else MaterialTheme.typography.titleLarge)
            if (form.addon == null || state == null) Text(about(signedIn), style = body, color = Palette.TextDim) else Status(state)
        }
        Column(Modifier.padding(horizontal = side), verticalArrangement = Arrangement.spacedBy(10.dp)) { Fields(form, fields) }
        if (desk) Switched("Adult categories", fields.adult) { fields.adult = it } else SwitchRow("Adult categories", fields.adult) { fields.adult = it }
        form.problem?.let { Text(it, style = body, color = Palette.Rose, modifier = Modifier.padding(horizontal = side).semantics { liveRegion = LiveRegionMode.Polite }) }
        val done = if (form.addon == null) "Sign in" else "Save"
        if (desk) Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            DeskButton(done, main = true, enabled = fields.ready, busy = form.working, onClick = fields.save)
            if (form.addon != null) {
                WordOnly("Update the lists", enabled = !form.working && state?.loading == false, onClick = vm::refreshIptv)
                WordOnly("Remove", enabled = !form.working, color = Palette.Rose) { vm.askRemove(form.addon) }
            }
        } else Column(Modifier.padding(horizontal = side)) {
            Button(onClick = fields.save, enabled = fields.ready && !form.working, modifier = Modifier.fillMaxWidth()) {
                if (form.working) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp)) else Text(done)
            }
            if (form.addon != null) {
                TextButton(onClick = vm::refreshIptv, enabled = !form.working && state?.loading == false, modifier = Modifier.fillMaxWidth()) { Text("Update the lists") }
                TextButton(onClick = { vm.askRemove(form.addon) }, enabled = !form.working, modifier = Modifier.fillMaxWidth()) { Text("Remove", color = shade(Palette.Rose)) }
            }
        }
    }
}

/** At the right, like every choice of the television. */
@Composable
private fun OnTv(form: IptvForm, fields: IptvFields, state: IptvState?, signedIn: Boolean, vm: AddonsViewModel) = SidePanel("IPTV", vm::closeIptv) {
    val room = Modifier.padding(horizontal = 16.dp)
    val new = form.addon == null || state == null
    if (state != null && !new) Status(state, room.padding(bottom = 10.dp))
    // (Right under the title: so they stand above the keyboard. Otherwise the whole panel is pushed up.)
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Fields(form, fields) }
    form.problem?.let { Text(it, room.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Rose) }
    PanelRow(if (form.working) "Signing in" else if (form.addon == null) "Sign in" else "Save", { if (!form.working) fields.save() }, icon = if (form.working) House.clock else House.check)
    PanelRow("Adult categories", { fields.adult = !fields.adult }, value = if (fields.adult) "Shown" else "Hidden")
    if (form.addon != null) {
        PanelRow(if (state?.loading == true) "Downloading the lists" else "Update the lists", { if (state?.loading == false) vm.refreshIptv() })
        PanelRow("Remove", { vm.askRemove(form.addon) }, icon = House.trash)
    }
    if (new) Text(about(signedIn), room.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = Stage.Read)
}

@Composable
private fun Fields(form: IptvForm, fields: IptvFields) {
    var seen by remember { mutableStateOf(false) }
    val wrong = form.problem != null
    val link = isPlaylistLink(fields.server)
    AccountField(
        "Server, or the link of your playlist", fields.server, { fields.server = it }, wrong = wrong, enabled = !form.working, type = null,
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = if (link) ImeAction.Done else ImeAction.Next),
        actions = KeyboardActions(onDone = { if (fields.ready) fields.save() }),
    )
    // It is all in the link.
    if (link) return
    AccountField(
        "Username", fields.user, { fields.user = it }, wrong = wrong, enabled = !form.working, type = ContentType.Username,
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, imeAction = ImeAction.Next),
    )
    AccountField(
        "Password", fields.password, { fields.password = it }, wrong = wrong, enabled = !form.working, type = ContentType.Password,
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { if (fields.ready) fields.save() }),
        look = if (seen) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = if (onTv) null else ({ TextButton(onClick = { seen = !seen }) { Text(if (seen) "Hide" else "Show") } }),
    )
}

/** What there is, what is being downloaded, and what went wrong. */
@Composable
private fun Status(state: IptvState, modifier: Modifier = Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val style = if (LocalDesk.current != null) DeskText.Body else MaterialTheme.typography.bodyMedium
    Text(state.host, style = style, color = Palette.TextDim)
    Text(state.summary(), style = style, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    state.problem?.takeIf { !state.loading }?.let { Text(it, style = style, color = Palette.Rose) }
}
