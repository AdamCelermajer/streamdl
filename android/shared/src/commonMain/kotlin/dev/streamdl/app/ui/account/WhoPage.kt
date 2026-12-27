package dev.streamdl.app.ui.account

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette

/**
 * All profiles of the account, one below the other, and beside the chosen one its PIN. [first]: the
 * one that is chosen. [onBack] null: the app was started in a profile with a PIN, and there is no way
 * around this page but another profile, or signing out.
 */
@Composable
internal fun WhoPage(app: AppViewModel, first: String?, onBack: (() -> Unit)?) {
    val profiles by app.profiles.state.collectAsStateWithLifecycle()
    var chosen by rememberSaveable { mutableStateOf(first) }
    val all = profiles.all
    val on = all.firstOrNull { it.id == chosen } ?: profiles.open
    val choose: (Profile) -> Unit = {
        chosen = it.id
        app.profiles.clearProblem()
        if (it.`open` && onBack != null) onBack() else if (!it.needsPin) app.profiles.open(it.id)
    }
    LaunchedEffect(Unit) { app.profiles.clearProblem() }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        val narrow = maxWidth < 700.dp
        val high = maxHeight
        val side = if (narrow) 24.dp else (maxWidth * 0.135f).coerceAtMost(320.dp)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = high).padding(start = side, end = 24.dp, top = 72.dp, bottom = 72.dp),
            verticalArrangement = Arrangement.spacedBy(if (narrow) 24.dp else 44.dp, Alignment.CenterVertically),
        ) {
            all.forEach { profile ->
                val here = profile.id == on?.id
                val pin: @Composable () -> Unit = {
                    if (here && profile.needsPin) Pin(profiles, below = narrow, onMove = { by -> all.getOrNull(all.indexOf(profile) + by)?.let { chosen = it.id; app.profiles.clearProblem() } }) { app.profiles.open(profile.id, it) }
                    else if (profiles.opening == profile.id) SmallWait()
                    else if (here) Problem(profiles.problem)
                }
                if (narrow) Column(verticalArrangement = Arrangement.spacedBy(18.dp)) { Name(profile, all, here, 64.dp) { choose(profile) }; pin() }
                else Row(horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) { Name(profile, all, here, 92.dp) { choose(profile) }; pin() }
            }
        }
        if (onBack != null) SquareButton(Ph.Back, "Back", Modifier.padding(start = if (narrow) 12.dp else 24.dp, top = 15.dp), onClick = onBack)
        else SignOutWord(app, Modifier.align(Alignment.BottomStart).padding(start = side - 14.dp, bottom = 16.dp))
    }
}

@Composable
private fun SignOutWord(app: AppViewModel, modifier: Modifier, vm: AccountViewModel = viewModel(key = "account") { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    WordButton("Sign out", Ph.SignOut, modifier, busy = state.busy, high = 42.dp) { asking = true }
    if (asking) SignOutQuestion(app, vm, onClose = { asking = false })
}

@Composable
private fun Name(profile: Profile, all: List<Profile>, on: Boolean, face: Dp, onClick: () -> Unit) {
    // (Its light is a little larger than what it is on.)
    Row(
        Modifier.offset(x = (-10).dp).press(12.dp, label = "Open", onClick = onClick).semantics { selected = on }.padding(start = 10.dp, end = 20.dp, top = 6.dp, bottom = 6.dp).alpha(if (on) 1f else 0.5f),
        horizontalArrangement = Arrangement.spacedBy(if (face > 80.dp) 36.dp else 20.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        ProfileFace(profile, all, face)
        val style = if (LocalDesk.current == null) MaterialTheme.typography.headlineMedium else if (face > 80.dp) DeskText.Name.copy(fontSize = 88.sp, lineHeight = 92.sp) else DeskText.Page
        Text(profile.name, style = style, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(min = if (face > 80.dp) 220.dp else 0.dp, max = 560.dp))
    }
}

/** Entered with its last number. What was typed is nowhere but here. [below]: under the name, not beside it. [onMove]: to the profile above or below. */
@Composable
private fun Pin(profiles: ProfilesState, below: Boolean, onMove: (Int) -> Unit, onEntered: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    val busy = profiles.opening != null
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    // It shakes its head.
    val aside = remember { Animatable(0f) }
    LaunchedEffect(profiles.wrongPins) {
        if (profiles.problem == null) return@LaunchedEffect
        pin = ""
        aside.animateTo(0f, keyframes { durationMillis = 380; -12f at 60; 10f at 140; -7f at 220; 4f at 300 })
    }
    LaunchedEffect(profiles.problem) { if (profiles.problem != null) pin = "" }
    Column {
        BasicTextField(
            pin,
            { typed ->
                val numbers = typed.filter { it in '0'..'9' }.take(PIN_LENGTH)
                if (!busy && numbers != pin) {
                    pin = numbers
                    if (numbers.length == PIN_LENGTH) onEntered(numbers)
                }
            },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.None),
            modifier = Modifier.offset(x = aside.value.dp).focusRequester(focus).semantics { contentDescription = "PIN"; password() }.onPreviewKeyEvent {
                val by = when (it.key) { Key.DirectionUp -> -1; Key.DirectionDown -> 1; else -> 0 }
                if (by != 0 && !busy && it.type == KeyEventType.KeyDown) onMove(by)
                by != 0
            },
            decorationBox = { field ->
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(PIN_LENGTH) { place ->
                        val round = RoundedCornerShape(8.dp)
                        Box(
                            Modifier.size(58.dp, 72.dp).background(Color(0x1CF3F2EF), round).then(if (place == pin.length && !busy) Modifier.border(3.dp, Palette.Text, round) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) { if (place < pin.length) Box(Modifier.size(14.dp).background(Palette.Text, CircleShape)) }
                    }
                    if (busy) SmallWait()
                    // (The keyboard needs it. The boxes show what is in it.)
                    Box(Modifier.size(0.dp).alpha(0f)) { field() }
                }
            },
        )
        // (Beside a name it takes no room: the boxes stay where they are.)
        Box(if (below) Modifier else Modifier.height(0.dp).wrapContentHeight(Alignment.Top, unbounded = true)) { Problem(profiles.problem) }
    }
}

@Composable
private fun Problem(text: String?) {
    if (text != null) Text(text, style = DeskText.Body, color = Palette.Rose, modifier = Modifier.padding(top = 10.dp).widthIn(max = 460.dp).semantics { liveRegion = LiveRegionMode.Polite })
}
