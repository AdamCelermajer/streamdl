package dev.streamdl.app.ui.account

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.bridge.User
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.desk.DeskMenu
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.MenuGround
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.MenuRule
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette

/** The corner at the top right of a computer's window: who is signed in, with a small menu, or the way to sign in. */
@Composable
internal fun AccountCorner(app: AppViewModel, onSignIn: () -> Unit) {
    val user by app.user.collectAsStateWithLifecycle()
    val known by app.userKnown.collectAsStateWithLifecycle()
    val current = user
    when {
        !known -> Spacer(Modifier.size(36.dp))
        current == null -> WordButton("Sign in", Ph.Person, Modifier.padding(start = 14.dp), high = 42.dp, onClick = onSignIn)
        else -> Circle(app, current)
    }
}

/** Its middle is left out: a computer's text can only be cut at its end. */
internal fun shortened(text: String, most: Int = 34): String = if (text.length <= most) text else text.take(most / 2 - 1) + "…" + text.takeLast(most - most / 2)

@Composable
private fun Circle(app: AppViewModel, user: User, vm: AccountViewModel = viewModel(key = "account") { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    val profiles by app.profiles.state.collectAsStateWithLifecycle()
    val profile = profiles.open?.takeIf { profiles.several }
    val name = profile?.name ?: user.email
    var open by remember { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    LaunchedEffect(state.error) {
        state.error?.let {
            app.say(it)
            vm.clearError()
        }
    }
    LaunchedEffect(state.synced) { if (state.synced) app.say("Up to date") }
    // Also with one profile: another can have been made on another device.
    LaunchedEffect(open) { if (open) app.profiles.refresh() }
    val add = { app.profiles.add { app.say(fullText(it)) } }
    val busy = state.busy || profiles.opening != null
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.press(18.dp, source = source, enabled = !busy) { open = true }.semantics { contentDescription = "Signed in as $name" }) {
            if (profile != null) ProfileFace(profile, profiles.all, 36.dp) else Avatar(user, 36.dp, back = Palette.AmberDeep, letter = Palette.Amber)
            if (!open) Hint(name, source)
        }
        if (busy) CircularProgressIndicator(Modifier.size(42.dp), color = Palette.Text, strokeWidth = 2.dp)
        if (profile == null) DeskMenu(open, onDismiss = { open = false }, title = shortened(user.email)) {
            listOf(
                MenuLine("Add profile", Ph.Add, run = add),
                MenuLine("Sign out", Ph.SignOut) { signingOut = true },
            )
        }
        else if (open) ProfileMenu(app, profiles, onDismiss = { open = false }, onAdd = add, onSync = vm::sync, onSignOut = { signingOut = true })
    }
    if (signingOut) SignOutQuestion(app, vm, onClose = { signingOut = false })
}

/** The account's profiles, and what can be done with the account. */
@Composable
private fun ProfileMenu(app: AppViewModel, profiles: ProfilesState, onDismiss: () -> Unit, onAdd: () -> Unit, onSync: () -> Unit, onSignOut: () -> Unit) {
    val all = profiles.all
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    MenuGround(onDismiss, Modifier.width(290.dp)) {
        all.forEach { profile ->
            Row(
                Modifier.fillMaxWidth().height(52.dp).then(if (profile.`open`) Modifier.focusRequester(focus) else Modifier).press(7.dp) {
                    onDismiss()
                    app.profiles.choose(profile, onProblem = app::say)
                }.semantics { selected = profile.`open` }.padding(start = 12.dp, end = if (profiles.mayEdit) 5.dp else 12.dp).alpha(if (profile.locked) 0.5f else 1f),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileFace(profile, all, 36.dp)
                Text(
                    profile.name, style = DeskText.Body.copy(fontSize = 18.sp, fontWeight = if (profile.`open`) FontWeight(650) else null), color = Palette.Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (profile.`open`) Icon(Ph.Check, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(20.dp))
                else if (profile.needsPin) Icon(Ph.Lock, contentDescription = "Has a PIN", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                if (profiles.mayEdit) SquareButton(Ph.Edit, "Change ${profile.name}", size = 36.dp, iconSize = 20.dp, tint = Palette.TextDim) {
                    onDismiss()
                    app.profiles.edit(profile)
                }
            }
        }
        MenuRule()
        listOfNotNull(("Add profile" to onAdd).takeIf { profiles.mayEdit }, "Sync now" to onSync, "Sign out" to onSignOut).forEach { (text, run) ->
            Row(Modifier.fillMaxWidth().height(44.dp).press(7.dp) { onDismiss(); run() }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text, style = DeskText.Body, color = Palette.Text)
            }
        }
    }
}
