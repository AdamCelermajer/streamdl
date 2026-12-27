package dev.streamdl.app.ui.account

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.User
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.desk.DeskMenu
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.MenuLine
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
        current == null -> WordButton("Sign in", Ph.Person, high = 42.dp, onClick = onSignIn)
        else -> Circle(app, current)
    }
}

/** Its middle is left out: a computer's text can only be cut at its end. */
internal fun shortened(text: String, most: Int = 34): String = if (text.length <= most) text else text.take(most / 2 - 1) + "…" + text.takeLast(most - most / 2)

@Composable
private fun Circle(app: AppViewModel, user: User, vm: AccountViewModel = viewModel(key = "account") { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    LaunchedEffect(state.error) {
        state.error?.let {
            app.say(it)
            vm.clearError()
        }
    }
    Box {
        Box(Modifier.press(18.dp, source = source, enabled = !state.busy) { open = true }.semantics { contentDescription = "Signed in as ${user.email}" }) {
            Avatar(user, 36.dp, back = Palette.AmberDeep, letter = Palette.Amber)
            if (!open) Hint(user.email, source)
        }
        DeskMenu(open, onDismiss = { open = false }, title = shortened(user.email)) { listOf(MenuLine("Sign out", Ph.SignOut) { signingOut = true }) }
    }
    if (signingOut) SignOutQuestion(app, vm, onClose = { signingOut = false })
}
