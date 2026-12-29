package dev.streamdl.app.ui.account

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.bridge.ProfileDraft
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Question
import dev.streamdl.app.ui.desk.Sheet
import dev.streamdl.app.ui.desk.closeRoom
import dev.streamdl.app.ui.settings.SwitchRow
import dev.streamdl.app.ui.settings.Switched
import dev.streamdl.app.ui.settings.WordOnly
import dev.streamdl.app.ui.theme.Palette

/** One profile of the account: its name, picture and PIN, and what it may do. [profile] null: a new one. */
@Composable
internal fun ProfileSheet(app: AppViewModel, profile: Profile?, onClose: () -> Unit) {
    val state by app.profiles.state.collectAsStateWithLifecycle()
    val desk = LocalDesk.current != null
    var name by rememberSaveable { mutableStateOf(profile?.name.orEmpty()) }
    var avatar by rememberSaveable { mutableStateOf(profile?.avatar) }
    var hasPin by rememberSaveable { mutableStateOf(profile?.needsPin == true) }
    // Digits are seen while they are typed: nobody has to enter them twice.
    var pin by rememberSaveable { mutableStateOf("") }
    var managesAddons by rememberSaveable { mutableStateOf(profile?.managesAddons ?: true) }
    var copyAddons by rememberSaveable { mutableStateOf(true) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var changingPin by rememberSaveable { mutableStateOf(profile?.needsPin != true) }
    val typing = hasPin && changingPin
    val ready = name.isNotBlank() && (!typing || pin.length == PIN_LENGTH)
    val save = {
        app.profiles.save(
            profile?.id,
            ProfileDraft(
                name = name, avatar = avatar.takeIf { it != profile?.avatar },
                pin = if (typing) pin else if (!hasPin && profile?.needsPin == true) "" else null,
                managesAddons = managesAddons, copyAddons = copyAddons,
            ),
        )
    }
    // (A switch of a phone has its own room at its sides.)
    val side = if (desk) 0.dp else 16.dp
    Sheet(onClose) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(start = 24.dp - side, end = 24.dp - side, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(Modifier.padding(start = side, end = side + closeRoom()), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val place = if (profile == null) state.all.size.coerceAtLeast(1) else state.all.indexOfFirst { it.id == profile.id }.coerceAtLeast(0)
                val picture = if (avatar != null && avatar != profile?.avatar) pictureOf(avatar!!) else profile?.let(::pictureOf)
                ProfileFace(name, picture, place, 64.dp)
                AccountField(
                    "Name", name, { name = it.take(NAME_LENGTH) }, wrong = false, enabled = !state.saving, type = ContentType.PersonFirstName,
                    keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), modifier = Modifier.weight(1f),
                )
            }
            // (Around each there is room for the ring.)
            FlowRow(Modifier.padding(horizontal = side).offset(x = (-5).dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Pictures.forEach { n ->
                    ProfileFace(
                        "", pictureOf(n), n, 46.dp,
                        Modifier.semantics { contentDescription = "Picture ${n + 1}"; selected = n == avatar }
                            .border(2.5.dp, if (n == avatar) Palette.Text else Color.Transparent, CircleShape).padding(5.dp)
                            .clip(CircleShape).clickable(enabled = !state.saving, role = Role.RadioButton) { avatar = n },
                    )
                }
            }
            Column {
                Switching("PIN", hasPin) { hasPin = it }
                if (typing) AccountField(
                    "Four digits", pin, { typed -> pin = typed.filter { it in '0'..'9' }.take(PIN_LENGTH) }, wrong = false, enabled = !state.saving, type = ContentType.NewPassword,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), modifier = Modifier.padding(horizontal = side, vertical = 8.dp),
                ) else if (hasPin) Word("Change PIN") { changingPin = true }
                if (profile?.main != true) Switching("Can change addons", managesAddons) { managesAddons = it }
                if (profile == null) Switching("Copy my addons", copyAddons) { copyAddons = it }
            }
            state.problem?.let {
                Text(it, style = if (desk) DeskText.Body else MaterialTheme.typography.bodyMedium, color = Palette.Rose, modifier = Modifier.padding(horizontal = side).semantics { liveRegion = LiveRegionMode.Polite })
            }
            val done = if (profile == null) "Add profile" else "Save"
            if (desk) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                DeskButton(done, main = true, enabled = ready, busy = state.saving, onClick = save)
                if (profile?.main == false) WordOnly("Delete profile", enabled = !state.saving, color = Palette.Rose) { deleting = true }
            } else Column(Modifier.padding(horizontal = side)) {
                Button(onClick = save, enabled = ready && !state.saving, modifier = Modifier.fillMaxWidth()) {
                    if (state.saving) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp)) else Text(done)
                }
                if (profile?.main == false) TextButton(onClick = { deleting = true }, enabled = !state.saving, modifier = Modifier.fillMaxWidth()) { Text("Delete profile", color = shade(Palette.Rose)) }
            }
        }
    }
    if (deleting && profile != null) Question(
        "Delete ${profile.name}?", "Its library and addons are deleted on all your devices. Its downloads go to ${state.all.firstOrNull { it.main }?.name ?: "the main profile"}.",
        yes = "Delete", no = "Keep", danger = true, onClose = { deleting = false },
    ) { app.profiles.delete(profile.id) }
}

private const val NAME_LENGTH = 40

@Composable
private fun Switching(name: String, on: Boolean, onChange: (Boolean) -> Unit) = if (LocalDesk.current == null) SwitchRow(name, on, onChange) else Switched(name, on, onChange)

@Composable
private fun Word(text: String, onClick: () -> Unit) = if (LocalDesk.current == null) TextButton(onClick) { Text(text) } else WordOnly(text, Modifier.padding(vertical = 8.dp), onClick = onClick)
