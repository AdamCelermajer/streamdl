package dev.streamdl.app.ui.account

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.QrCode
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.streams.asSentence
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.tv.SceneMoves
import dev.streamdl.app.ui.tv.TvSide
import dev.streamdl.app.ui.tv.rememberWaiting
import dev.streamdl.app.ui.tv.windowScene

/** Signing in on a television: the code for the phone is there at once, beside the lit window. [onGuest]: on the first start, to go on without an account. */
@Composable
internal fun TvSignIn(vm: AccountViewModel, state: AccountState, typing: Boolean, onTyping: (Boolean) -> Unit, email: String, onEmail: (String) -> Unit, password: String, onPassword: (String) -> Unit, onGuest: (() -> Unit)?) {
    val breath = rememberWaiting()
    val moves = remember(breath) { SceneMoves({ breath.lamp() }, { breath.lamp() }, { breath.lamp() }, { breath.lamp() }, breath.tail) }
    Box(Modifier.fillMaxSize().background(Stage.Room)) {
        Canvas(Modifier.fillMaxSize()) { windowScene(Offset(156.dp.toPx(), 216.dp.toPx()), 4.dp.toPx(), moves) }
        Box(Modifier.padding(start = 470.dp, end = TvSide).fillMaxSize()) {
            if (typing) WithPassword(vm, state, email, onEmail, password, onPassword) else WithPhone(vm, state, { onTyping(true) }, onGuest)
        }
    }
}

@Composable
private fun WithPhone(vm: AccountViewModel, state: AccountState, onPassword: () -> Unit, onGuest: (() -> Unit)?) {
    var register by rememberSaveable { mutableStateOf(false) }
    // Not while an answer to the password is awaited: nothing is begun then.
    LaunchedEffect(state.busy) { if (!state.busy && state.signedIn == null && state.page == null && state.pageError == null) vm.loginOnPhone(register) }
    val page = state.page
    val failed = state.pageError
    // The keys are others once it failed: the remote begins anew.
    val remote = rememberRemotePlace(failed != null)
    val begin = Modifier.remotePlace(remote, "first", first = true)
    Text(if (register) "Create an account with your phone" else "Sign in with your phone", Modifier.padding(top = 82.dp), style = poster(if (register) 36 else 44, 42), maxLines = 1, softWrap = false)
    val code by animateFloatAsState(if (page != null) 1f else 0.25f, tween(220), label = "code")
    if (failed != null) return Column(Modifier.padding(top = 140.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(asSentence(failed), Modifier.widthIn(max = 380.dp).heightIn(min = 56.dp), style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp), color = Stage.Paper, maxLines = 6, overflow = TextOverflow.Ellipsis)
        Button({ vm.loginOnPhone(register) }, begin) { Text("Try again", maxLines = 1) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onPassword) { Text("Use email and password", maxLines = 1) }
            if (onGuest != null) Button(onGuest) { Text("Skip", maxLines = 1) }
        }
    }
    Box(Modifier.padding(top = 152.dp).size(196.dp).clip(RoundedCornerShape(12.dp)).graphicsLayer { alpha = code }.background(Stage.Paper), contentAlignment = Alignment.Center) {
        page?.let { QrCode(it.url, "QR code of ${it.short}", Modifier.fillMaxSize()) }
    }
    Column(Modifier.padding(start = 220.dp, top = 158.dp).height(190.dp).fillMaxWidth()) {
        if (page != null) {
            Text("Scan the code with the camera, or open", style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp), color = Stage.Read)
            Text(page.short, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp, lineHeight = 24.sp), maxLines = 2)
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).pulse(rememberPulse()).drawBehind { drawCircle(Stage.Lamp) })
            Text(if (page != null) "Waiting for your phone" else "Getting a code", style = MaterialTheme.typography.bodyMedium, color = Stage.Mid, maxLines = 1)
        }
    }
    Column(Modifier.padding(top = 388.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (onGuest != null) Button(onGuest, begin) { Text("Continue without an account", maxLines = 1) }
        Button(onPassword, if (onGuest == null) begin else Modifier) { Text("Use email and password", maxLines = 1) }
        if (onGuest == null) Button({ register = !register; vm.loginOnPhone(register) }) { Text(if (register) "I have an account" else "Create a Stremio account", maxLines = 1) }
    }
}

@Composable
private fun WithPassword(vm: AccountViewModel, state: AccountState, email: String, onEmail: (String) -> Unit, password: String, onPassword: (String) -> Unit) {
    var shown by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val remote = rememberRemotePlace()
    val submit = {
        focus.clearFocus()
        vm.login(email, password)
    }
    Text("Sign in to Stremio", Modifier.padding(top = 82.dp), style = poster(44, 42), maxLines = 1)
    Column(Modifier.padding(top = 152.dp).width(400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AccountField(
            "Email", email, { onEmail(it); vm.clearError() }, wrong = state.error != null, enabled = !state.busy, type = ContentType.EmailAddress + ContentType.Username,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next), modifier = Modifier.remotePlace(remote, "email", first = true),
        )
        AccountField(
            "Password", password, { onPassword(it); vm.clearError() }, wrong = state.error != null, enabled = !state.busy, type = ContentType.Password,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { submit() }), look = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        )
        Text(state.error.orEmpty(), Modifier.heightIn(min = 22.dp), style = MaterialTheme.typography.bodyMedium, color = Stage.Paper, maxLines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(submit, enabled = !state.busy) { Text(if (state.busy) "Signing in" else "Sign in", maxLines = 1) }
            Button({ shown = !shown }) { Text(if (shown) "Hide the password" else "Show the password", maxLines = 1) }
        }
    }
}
