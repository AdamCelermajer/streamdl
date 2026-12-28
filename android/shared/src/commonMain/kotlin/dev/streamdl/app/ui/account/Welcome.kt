package dev.streamdl.app.ui.account

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import coil3.compose.AsyncImage
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.MenuBackHandler
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.OutlinedButton
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.leftByArrows
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.takesClearedFocus
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Raised
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.hasFocusFirst
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.icons.Visibility
import dev.streamdl.app.ui.icons.VisibilityOff
import dev.streamdl.app.ui.settings.WordOnly
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.Show
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.withContext

/** Stremio's own page: help with a forgotten password is under its sign-in form. */
private const val LOGIN_PAGE = "https://www.stremio.com/login"

/** One of the app's own pictures ([dev.streamdl.app.platform.AppPlatform.picture]), or nothing where it is missing. */
@Composable
fun AppPicture(name: String, modifier: Modifier = Modifier, alignment: Alignment = Alignment.Center) {
    val bytes by produceState<ByteArray?>(null, name) { value = withContext(ioDispatcher) { runCatching { Platform.current.picture(name) }.getOrNull() } }
    AsyncImage(bytes, contentDescription = null, contentScale = ContentScale.Crop, alignment = alignment, modifier = modifier)
}

/** The first start: sign in with Stremio, or go on as a guest. In place of the app, until one is chosen. */
@Composable
fun FirstStart(app: AppViewModel) {
    Box(Modifier.fillMaxSize().takesClearedFocus()) { SignInScreen(app, onBack = {}, onDone = app::welcomed, onGuest = app::welcomed) }
}

/** Where the cat and the light are in the picture, from its top. In a low place a little higher: the light keeps its upper edge. */
private const val FOCUS = 0.47f
private const val FOCUS_LOW = 0.42f

/** The picture, cut around the cat however low the place for it is. Its top is dark, which the status bar needs. */
private val AroundTheCat = Alignment { size, space, _ ->
    val focus = if (space.height < size.height * 0.4f) FOCUS_LOW else FOCUS
    val top = (size.height * focus - space.height / 2f).roundToInt().coerceIn(0, (size.height - space.height).coerceAtLeast(0))
    IntOffset((space.width - size.width) / 2, -top)
}

/** What the light is multiplied with at its lowest: a lamp gets warmer as it goes down, not grey. */
private val Ember = Color(0xFFC77A42)

/** The cat before its screen. [waiting]: the light, which is all there is in that room, comes and goes slowly. */
@Composable
private fun Cat(waiting: Boolean, fade: Brush, modifier: Modifier = Modifier) {
    val shade = remember { Animatable(0f) }
    LaunchedEffect(waiting) {
        // (With animations switched off on the phone the light stays as it is.)
        val moves = coroutineContext[MotionDurationScale]?.scaleFactor != 0f
        if (waiting && moves) shade.animateTo(1f, infiniteRepeatable(tween(1900, easing = FastOutSlowInEasing), RepeatMode.Reverse))
        else shade.animateTo(0f, tween(500))
    }
    Box(modifier) {
        AppPicture("welcome", Modifier.fillMaxSize(), AroundTheCat)
        // Modulate, not Multiply: that one is a plain cover over the picture before Android 10. The same for full colours.
        Box(Modifier.fillMaxSize().drawBehind { if (shade.value > 0f) drawRect(lerp(Color.White, Ember, shade.value), blendMode = BlendMode.Modulate) })
        Box(Modifier.fillMaxSize().background(fade))
    }
}

/** The page of the welcome and of signing in: the cat, and [words] below it (beside it on a phone on its side). */
@Composable
private fun Scene(waiting: Boolean = false, onBack: (() -> Unit)? = null, arrow: FocusRequester, words: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Ink)) {
        val share = if (maxWidth >= 600.dp) 0.72f else 0.68f
        // Without the keyboard: what it leaves of an upright 16:9 phone is wider than high. The page
        // would be another one then, the field gone, and the keyboard with it.
        val beside = maxWidth > maxHeight
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val height = maxHeight
            if (beside) {
                if (onTv) Box(Modifier.fillMaxSize()) {
                    // Cut as every still in the app is, and the words to the right of it.
                    val corner = remember { Path() }
                    Cat(waiting, SolidColor(Color.Transparent), Modifier.width(560.dp).fillMaxHeight().clipToBounds().drawWithContent {
                        drawContent()
                        corner.rewind()
                        corner.moveTo(size.width + 1, 0f)
                        corner.lineTo(size.width + 1, size.height + 1)
                        corner.lineTo(size.width - size.height * 0.27f, size.height + 1)
                        corner.close()
                        drawPath(corner, Palette.Ink)
                    })
                    Column(
                        Modifier.align(Alignment.CenterEnd).padding(end = PageSide).width(328.dp).verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
                        verticalArrangement = Arrangement.Center,
                    ) { words() }
                } else Row(Modifier.fillMaxSize()) {
                    Cat(waiting, Brush.horizontalGradient(0.78f to Color.Transparent, 1f to Palette.Ink), Modifier.weight(1f).fillMaxHeight())
                    Column(
                        Modifier.weight(1f).fillMaxHeight().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = if (LocalDesk.current == null) Alignment.CenterHorizontally else Alignment.Start,
                    ) { words() }
                }
            } else {
                // The words and buttons take what they need (large text sizes, short screens, the keyboard), the picture the rest.
                Layout(
                    content = {
                        Box {
                            Cat(waiting, Brush.verticalGradient(0.62f to Color.Transparent, 1f to Palette.Ink), Modifier.fillMaxSize())
                            // For the clock and the arrow, where the cut leaves no dark above the light.
                            Box(Modifier.fillMaxWidth().height(96.dp).background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.7f), 1f to Color.Transparent)))
                        }
                        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) { words() }
                    },
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                ) { (picture, words), constraints ->
                    val page = height.roundToPx()
                    val text = words.measure(constraints.copy(minHeight = 0))
                    val most = (height * share).roundToPx()
                    val top = (page - text.height).coerceIn(minOf(most, maxOf(112.dp, height * 0.2f).roundToPx()), most)
                    val image = picture.measure(Constraints.fixed(constraints.maxWidth, top))
                    val whole = maxOf(page, top + text.height)
                    layout(constraints.maxWidth, whole) {
                        image.place(0, 0)
                        text.place(0, top + (whole - top - text.height) / 2)
                    }
                }
            }
        }
        if (onBack != null && LocalDesk.current != null) SquareButton(Ph.Back, "Back", Modifier.padding(18.dp).focusRequester(arrow), onClick = onBack)
        else if (onBack != null && !onTv) IconButton(onClick = onBack, modifier = Modifier.focusRequester(arrow).safeDrawingPadding().padding(4.dp).size(48.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Palette.Text)
        }
    }
}

/** Beside the picture of a television or a computer the words begin on one line. */
private val Middle: TextAlign @Composable get() = if (onTv || LocalDesk.current != null) TextAlign.Start else TextAlign.Center

/** What is under the picture: a title, on a television a sentence, then buttons. */
@Composable
private fun Words(title: String, text: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val desk = LocalDesk.current != null
    val style = if (desk) DeskText.Page else if (!onTv) MaterialTheme.typography.headlineSmall else if (title.length < 12) MaterialTheme.typography.displayLarge else MaterialTheme.typography.headlineMedium
    Column(Modifier.widthIn(max = if (desk) 400.dp else 420.dp).fillMaxWidth(), horizontalAlignment = if (desk || onTv) Alignment.Start else Alignment.CenterHorizontally) {
        Text(title, style = style, textAlign = Middle)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim, textAlign = Middle, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(if (desk) 26.dp else if (text != null) 24.dp else 18.dp))
        content()
    }
}

/** The one thing to do on a page. [busy]: it is being done. */
@Composable
private fun MainButton(text: String, onClick: () -> Unit, enabled: Boolean = true, busy: Boolean = false, modifier: Modifier = Modifier) {
    if (LocalDesk.current != null) {
        DeskButton(text, modifier, main = true, enabled = enabled || busy, busy = busy, onClick = onClick)
        return
    }
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        // Not grey while it works: the page would seem to go out.
        colors = if (busy) ButtonDefaults.buttonColors(disabledContainerColor = Palette.AmberDeep, disabledContentColor = Palette.Amber) else ButtonDefaults.buttonColors(),
    ) {
        if (busy) CircularProgressIndicator(strokeWidth = 2.dp, color = Palette.Amber, modifier = Modifier.size(20.dp))
        else Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun OtherButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    if (LocalDesk.current != null) QuietButton(text, onClick, enabled)
    else OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = shade(Palette.Text), textAlign = TextAlign.Center)
    }
}

@Composable
private fun Fault(text: String?) {
    if (text != null) Text(
        text, style = MaterialTheme.typography.bodyMedium, color = Palette.Rose, textAlign = Middle,
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun QuietButton(text: String, onClick: () -> Unit, enabled: Boolean = true, color: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    if (LocalDesk.current != null) WordOnly(text, modifier, enabled, if (color == Color.Unspecified) Palette.Text else color, onClick)
    else TextButton(onClick = onClick, enabled = enabled, modifier = modifier) { Text(text, color = color, textAlign = TextAlign.Center) }
}

@Composable
private fun Welcome(onSignIn: () -> Unit, onGuest: () -> Unit) {
    Words(if (onTv) "StreamDL" else "Watch now,\nor save it for later", if (onTv) "Watch now, or save it for later." else null) {
        MainButton(if (onTv) "Sign in with your phone" else "Sign in with Stremio", onSignIn, modifier = Modifier.remotePlace(rememberRemotePlace(), "sign in", first = true))
        Spacer(Modifier.height(10.dp))
        OtherButton(if (onTv) "Continue without an account" else "Continue as guest", onGuest)
    }
}

/** What the sign-in page shows under the cat. */
private sealed interface Step {
    data object Welcome : Step
    data object Ways : Step
    data object Password : Step
    data class Browser(val page: BrowserPage) : Step
}

/** Signing in with the Stremio account: on Stremio's own page in the browser, or here with email and password.
 * [onDone]: signed in. With [onGuest] it begins with the welcome, in the same scene. */
@Composable
fun SignInScreen(app: AppViewModel, onBack: () -> Unit, onDone: () -> Unit, onGuest: (() -> Unit)? = null, vm: AccountViewModel = viewModel { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Secrets stay in plain `remember`: never written to the saved-state bundle.
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var welcome by rememberSaveable { mutableStateOf(onGuest != null) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val autofill = LocalAutofillManager.current
    val focus = LocalFocusManager.current
    val owner = LocalLifecycleOwner.current
    val done by rememberUpdatedState(onDone)

    val user = state.signedIn
    LaunchedEffect(user) {
        // The answer can come while the browser is still in front: a page can only be left once the app is back.
        if (user != null) owner.lifecycle.withResumed {
            vm.left()
            // The phone's password manager may offer to keep it; the app does not.
            if (password.isNotEmpty()) autofill?.commit()
            app.say("Signed in as ${user.email}")
            done()
        }
    }

    val page = state.page
    val step = when {
        page != null -> Step.Browser(page)
        typing -> Step.Password
        welcome -> Step.Welcome
        else -> Step.Ways
    }
    // Signed in after all: the answer came when the user had gone back to the welcome.
    val known by app.user.collectAsStateWithLifecycle()
    LaunchedEffect(known, step) { if (known != null && step == Step.Welcome) done() }

    val back: () -> Unit = {
        focus.clearFocus()
        when (step) {
            is Step.Browser -> vm.stopBrowser()
            Step.Password -> { typing = false; vm.clearError() }
            Step.Ways -> if (onGuest != null) { vm.stopBrowser(); welcome = true } else onBack()
            Step.Welcome -> onBack()
        }
    }
    if (onTv) {
        // The first page of all: Back leaves the app, as it does everywhere.
        if (typing || onGuest == null) MenuBackHandler {
            focus.clearFocus()
            if (typing) {
                typing = false
                vm.clearError()
            } else {
                vm.stopBrowser()
                onBack()
            }
        }
        return TvSignIn(vm, state, typing, {
            if (it) vm.stopBrowser()
            typing = it
        }, email, { text -> email = text }, password, { text -> password = text }, onGuest?.let { guest ->
            {
                vm.stopBrowser()
                guest()
            }
        })
    }
    if (step != Step.Welcome && (step != Step.Ways || onGuest != null)) {
        MenuBackHandler(onBack = back)
        LocalDesk.current?.OnBack(back)
    }
    val arrow = remember { FocusRequester() }
    Scene(waiting = step is Step.Browser, onBack = if (step == Step.Welcome) null else back, arrow) {
        // The picture gives way as the words grow, in the same movement.
        AnimatedContent(
            step, contentAlignment = Alignment.TopCenter,
            transitionSpec = { fadeIn(tween(220, delayMillis = 90)) togetherWith fadeOut(tween(90)) using SizeTransform(clip = false) { _, _ -> tween(300) } },
        ) {
            when (it) {
                Step.Welcome -> Welcome(onSignIn = { welcome = false }, onGuest = onGuest ?: {})
                Step.Ways -> Ways(vm, state) { typing = true; vm.clearError() }
                Step.Password -> EmailAndPassword(vm, state, email, { text -> email = text }, password, { text -> password = text }, arrow)
                is Step.Browser -> InBrowser(it.page, state.pageError, vm)
            }
        }
    }
}

@Composable
private fun Ways(vm: AccountViewModel, state: AccountState, onPassword: () -> Unit) {
    val browser = LocalUriHandler.current
    val open = { url: String -> runCatching { browser.openUri(url) }.isSuccess }
    Words("Sign in to Stremio") {
        Fault(state.pageError)
        MainButton("Continue in the browser", { vm.loginInBrowser(register = false, open) }, enabled = !state.opening, busy = state.opening)
        Spacer(Modifier.height(10.dp))
        OtherButton("Use email and password", onPassword, enabled = !state.opening)
        Spacer(Modifier.height(4.dp))
        // The app is signed in with the new account, too.
        QuietButton("Create a Stremio account", { vm.loginInBrowser(register = true, open) }, enabled = !state.opening)
    }
}

@Composable
private fun EmailAndPassword(vm: AccountViewModel, state: AccountState, email: String, onEmail: (String) -> Unit, password: String, onPassword: (String) -> Unit, arrow: FocusRequester) {
    var showPassword by remember { mutableStateOf(false) }
    val send = remember { FocusRequester() }
    val eye = remember { FocusRequester() }
    val secret = remember { FocusRequester() }
    val desk = LocalDesk.current != null
    val browser = LocalUriHandler.current
    val focus = LocalFocusManager.current
    val submit = {
        focus.clearFocus()
        vm.login(email, password)
    }
    Words("Sign in to Stremio") {
        AccountField(
            "Email", email, { onEmail(it); vm.clearError() }, wrong = state.error != null, enabled = !state.busy, type = ContentType.EmailAddress + ContentType.Username,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.hasFocusFirst(),
        )
        Spacer(Modifier.height(10.dp))
        AccountField(
            "Password", password, { onPassword(it); vm.clearError() }, wrong = state.error != null, enabled = !state.busy, type = ContentType.Password,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            actions = KeyboardActions(onDone = { submit() }),
            look = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            // Tab goes on to the button that signs in; the eye comes after everything below it.
            modifier = if (desk) Modifier.focusRequester(secret).focusProperties { next = send } else Modifier,
        ) {
            val name = if (showPassword) "Hide the password" else "Show the password"
            if (desk) SquareButton(
                if (showPassword) Ph.EyeOff else Ph.Eye, name, Modifier.padding(end = 6.dp).focusRequester(eye).focusProperties { next = arrow }, tint = Palette.TextDim,
            ) { showPassword = !showPassword }
            else IconButton(onClick = { showPassword = !showPassword }) {
                Icon(if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = name, tint = Palette.TextDim)
            }
        }
        Spacer(Modifier.height(16.dp))
        // Under the fields: the first place the eye goes back to.
        Fault(state.error)
        MainButton("Sign in", submit, enabled = !state.busy, busy = state.busy, modifier = if (desk) Modifier.focusRequester(send).focusProperties { previous = secret } else Modifier)
        Spacer(Modifier.height(4.dp))
        QuietButton("Forgot your password?", { runCatching { browser.openUri(LOGIN_PAGE) }.getOrDefault(Unit) }, modifier = if (desk) Modifier.focusProperties { next = eye } else Modifier)
    }
}

/** A field without a frame until it is the one being typed in, or until what was typed is [wrong]. */
@Composable
internal fun AccountField(
    label: String, value: String, onValue: (String) -> Unit, wrong: Boolean, enabled: Boolean, type: ContentType, keyboard: KeyboardOptions,
    actions: KeyboardActions = KeyboardActions.Default, look: VisualTransformation = VisualTransformation.None, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null,
) {
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    val shape = if (onTv) MaterialTheme.shapes.small else RoundedCornerShape(if (LocalDesk.current == null) 16.dp else 8.dp)
    // On a computer the one that is typed in is lighter, as the search is, and has no line around it.
    val desk = LocalDesk.current != null
    val quiet = if (desk) Raised else Palette.Slate
    TextField(
        value = value, onValueChange = onValue, label = { Text(label) }, singleLine = true, enabled = enabled, visualTransformation = look,
        trailingIcon = trailing, keyboardOptions = keyboard, keyboardActions = actions, interactionSource = touch, shape = shape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = if (desk) Palette.Text.copy(alpha = 0.2f) else quiet, unfocusedContainerColor = quiet, disabledContainerColor = quiet,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth().border(1.5.dp, if (focused && !desk) Palette.Amber else if (wrong) Palette.Rose else Color.Transparent, shape).leftByArrows().semantics { contentType = type },
    )
}

/** Stremio's page is open in the browser: what to do there. The light above says that the app is waiting. */
@Suppress("DEPRECATION") // LocalClipboard takes no plain text on every platform.
@Composable
private fun InBrowser(page: BrowserPage, error: String?, vm: AccountViewModel) {
    val browser = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val again = { vm.openAgain { url -> runCatching { browser.openUri(url) }.isSuccess } }
    Words("Finish in your browser") {
        if (error == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(strokeWidth = 2.dp, color = Palette.Amber, modifier = Modifier.size(16.dp))
                Text("Waiting for Stremio", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            }
            Spacer(Modifier.height(22.dp))
            OtherButton("Open the page again", again)
        } else {
            // It does not open here: the address can be opened in another way, or on another device.
            Fault(error)
            SelectionContainer { Text(page.short, style = if (LocalDesk.current == null) MaterialTheme.typography.titleSmall else DeskText.Strong, textAlign = TextAlign.Center) }
            Spacer(Modifier.height(14.dp))
            MainButton("Copy link", { clipboard.setText(AnnotatedString(page.url)) })
            Spacer(Modifier.height(4.dp))
            QuietButton("Open the page again", again)
        }
        Spacer(Modifier.height(4.dp))
        QuietButton("Cancel", vm::stopBrowser, color = Palette.TextDim)
    }
}
