package dev.streamdl.app.ui.account

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.User
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.Menu
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.theme.Palette

/** The corner at the top right of a computer's window: who is signed in, with a small menu, or the way to sign in. */
@Composable
internal fun AccountCorner(app: AppViewModel, onSignIn: () -> Unit) {
    val user by app.user.collectAsStateWithLifecycle()
    val known by app.userKnown.collectAsStateWithLifecycle()
    val current = user
    when {
        !known -> Spacer(Modifier.size(30.dp))
        current == null -> DeskButton("Sign in", Modifier.height(32.dp), onClick = onSignIn)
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
        Box(Modifier.press(15.dp, source = source, enabled = !state.busy) { open = true }.semantics { contentDescription = "Signed in as ${user.email}" }) {
            Avatar(user, 30.dp, back = Palette.AmberDeep, letter = Palette.Amber)
            if (!open) Hint(user.email, source)
        }
        Menu(expanded = open, onDismiss = { open = false }) {
            Text(
                shortened(user.email), style = DeskText.Body, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(min = 180.dp, max = 300.dp).padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 12.dp),
            )
            HorizontalDivider(Modifier.padding(bottom = 6.dp), color = Palette.Line)
            Row(
                Modifier.fillMaxWidth().press(6.dp) {
                    open = false
                    signingOut = true
                }.heightIn(min = 36.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Text("Sign out", style = DeskText.Body, color = Palette.Rose) }
        }
    }
    if (signingOut) SignOutQuestion(app, vm, onClose = { signingOut = false })
}
