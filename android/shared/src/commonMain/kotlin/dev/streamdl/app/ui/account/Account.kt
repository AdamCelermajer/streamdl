package dev.streamdl.app.ui.account

import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.icons.Check
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.User
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.TextScale
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Question
import dev.streamdl.app.ui.desk.Sheet
import dev.streamdl.app.ui.desk.closeRoom
import dev.streamdl.app.ui.common.AlertDialog
import dev.streamdl.app.ui.common.ModalBottomSheet
import dev.streamdl.app.ui.common.OutlinedButton
import dev.streamdl.app.ui.common.SheetTop
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.sheetHandle
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Person
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class AccountState(
    val busy: Boolean = false,
    val error: String? = null,
    /** "Sync now" succeeded since this was opened. */
    val synced: Boolean = false,
    /** Stremio's page is about to open. */
    val opening: Boolean = false,
    /** Waiting until the user has signed in on Stremio's page. */
    val page: BrowserPage? = null,
    /** What went wrong on the way through the browser. */
    val pageError: String? = null,
    /** Just signed in: the page that asked can go, once it is in front again ([AccountViewModel.left]). */
    val signedIn: User? = null,
)

/** Stremio's page in the browser: its address, and a short one to type on another device. */
class BrowserPage(val url: String, val short: String)

/** Signing in and out, and "Sync now": for the sign-in page, the account sheet and Settings. Who is signed in: [AppViewModel.user]. */
class AccountViewModel : ViewModel() {
    private val _state = MutableStateFlow(AccountState())
    val state: StateFlow<AccountState> = _state

    /** The password is not kept. */
    fun login(email: String, password: String) {
        if (email.isBlank() || password.isEmpty()) {
            _state.update { it.copy(error = "Enter your email and password", pageError = null) }
            return
        }
        run {
            val user = try {
                it.login(email.trim(), password)
            } catch (e: CoreException.Auth) {
                // Stremio's own words are "Wrong passphrase" or "User not found".
                throw CoreException.Auth("Wrong email or password")
            }
            _state.update { state -> state.copy(signedIn = user) }
        }
    }

    private var browsing: Job? = null

    /**
     * Signing in on Stremio's own page, also with Facebook or Apple; with [register], making an
     * account there first. [open] shows the page in the browser. The app asks Stremio until the
     * user is done, also while it is behind the browser; [stopBrowser] ends that.
     */
    fun loginInBrowser(register: Boolean, open: (String) -> Boolean) {
        if (_state.value.busy || browsing?.isActive == true) return
        _state.update { it.copy(opening = true, error = null, pageError = null) }
        browsing = viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                val login = core.startBrowserLogin()
                val page = BrowserPage(if (register) login.registerPage else login.loginPage, "link.stremio.com/${login.code}")
                _state.update { it.copy(opening = false, page = page, pageError = if (open(page.url)) null else NO_BROWSER) }
                val user = core.finishBrowserLogin(login.code)
                // [page] stays: the way out is from the waiting, not over the choice.
                _state.update { it.copy(pageError = null, signedIn = user) }
            } catch (t: Throwable) {
                // (One that was ended says nothing any more: another may have begun.)
                currentCoroutineContext().ensureActive()
                val why = if (t is CoreException.Auth) "Stremio did not accept the sign-in." else t.userMessage()
                _state.update { it.copy(opening = false, page = null, pageError = why) }
            }
        }
    }

    /**
     * The same on a television, where the browser is the one of a phone: it reads the address off the screen. No
     * password is typed with a remote, and none is seen here. Another code replaces the one that is shown.
     */
    fun loginOnPhone(register: Boolean = false) {
        browsing?.cancel()
        browsing = null
        _state.update { it.copy(page = null) }
        loginInBrowser(register) { true }
    }

    fun openAgain(open: (String) -> Boolean) {
        val page = _state.value.page ?: return
        _state.update { it.copy(pageError = if (open(page.url)) null else NO_BROWSER) }
    }

    /** The user goes back to the choice. */
    fun stopBrowser() {
        browsing?.cancel()
        _state.update { it.copy(opening = false, page = null, pageError = null) }
    }

    /** The sign-in page has gone, or is about to. */
    fun left() = _state.update { it.copy(signedIn = null) }

    fun logout(onDone: () -> Unit = {}) = run {
        it.logout()
        onDone()
    }

    fun sync() = run {
        it.sync()
        _state.update { state -> state.copy(synced = true) }
    }

    /** The user is typing again: what was wrong with the last try is no longer said. */
    fun clearError() = _state.update { it.copy(error = null, pageError = null) }

    private fun run(block: suspend (StreamCore) -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null, pageError = null, synced = false) }
        viewModelScope.launch {
            try {
                block(CoreProvider.await())
                _state.update { it.copy(busy = false) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(busy = false, error = t.userMessage()) }
            }
        }
    }
}

private const val NO_BROWSER = "No browser found."

/**
 * The account in the bar at the top: who is signed in (a circle with their picture or first
 * letter), or "Sign in" for a guest. A tap opens the account, or [onSignIn].
 */
@Composable
fun AccountButton(app: AppViewModel, onSignIn: () -> Unit) {
    val user by app.user.collectAsStateWithLifecycle()
    val known by app.userKnown.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val current = user
    when {
        // The first moment of the app: neither is said before it is known.
        !known -> Spacer(Modifier.size(48.dp))
        current != null -> {
            val profiles by app.profiles.state.collectAsStateWithLifecycle()
            val profile = profiles.open?.takeIf { profiles.several }
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .clickable(interactionSource = null, indication = markIn(CircleShape), role = Role.Button, onClickLabel = "Open your account") { open = true }
                    .semantics { contentDescription = "Signed in as ${profile?.name ?: current.email}" },
                contentAlignment = Alignment.Center,
            ) { if (profile != null) ProfileFace(profile, profiles.all, 36.dp) else Avatar(current, 36.dp) }
            if (open) AccountSheet(app, current, onDismiss = { open = false })
        }
        else -> Box(
            Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(interactionSource = null, indication = markIn(CircleShape), role = Role.Button, onClick = onSignIn),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.padding(horizontal = 4.dp).clip(CircleShape).background(Palette.Slate)
                    .border(1.dp, Palette.Outline, CircleShape).padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Rounded.Person, contentDescription = null, tint = Palette.Amber, modifier = Modifier.size(18.dp))
                TextScale { Text("Sign in", style = MaterialTheme.typography.labelLarge, color = Palette.Text, maxLines = 1, softWrap = false) }
            }
        }
    }
}

/** The account's picture, or the first letter of its address. Says nothing by itself. */
@Composable
fun Avatar(user: User, size: Dp, back: Color = Palette.Amber, letter: Color = MaterialTheme.colorScheme.onPrimary) {
    Box(Modifier.size(size).clip(CircleShape).background(back).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
            Text(initialOf(user.email), color = letter, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.46f).sp)
        }
        // Over the letter: it stays when there is no picture, or none can be loaded.
        val picture = user.avatar
        if (picture != null) AsyncImage(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

internal fun fullText(most: Int) = "Your account can have $most profiles"

internal fun initialOf(email: String): String = email.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"

/** Who is signed in, what that does, "Sync now" and "Sign out". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSheet(app: AppViewModel, user: User, onDismiss: () -> Unit) {
    Sheet(onClose = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.padding(end = closeRoom()), verticalAlignment = Alignment.CenterVertically) {
                Avatar(user, 52.dp)
                Spacer(Modifier.width(14.dp))
                Text(user.email, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            val profiles by app.profiles.state.collectAsStateWithLifecycle()
            ProfileRows(app, profiles, onDismiss)
            AccountActions(app, user, onSignedOut = onDismiss)
        }
    }
}

/** The profiles of the account on a phone. A tap opens one. With only one there is just the way to make more. (Not on a television, where typing is slow.) */
@Composable
private fun ProfileRows(app: AppViewModel, profiles: ProfilesState, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) {
        app.profiles.clearProblem()
        app.profiles.refresh()
    }
    val edits = profiles.mayEdit && !Platform.current.isTv
    Column {
        if (profiles.several) profiles.all.forEach { profile ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium).clickable(enabled = profiles.opening == null, role = Role.Button) {
                    if (profile.needsPin && !profile.`open`) onDismiss()
                    app.profiles.choose(profile)
                }.semantics { selected = profile.`open` }.alpha(if (profile.locked) 0.5f else 1f),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ProfileFace(profile, profiles.all, 40.dp)
                Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                when {
                    profiles.opening == profile.id -> CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    profile.`open` -> Icon(Icons.Rounded.Check, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(20.dp))
                    profile.needsPin -> Icon(Ph.Lock, contentDescription = "Has a PIN", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                }
                if (edits) IconButton(onClick = { onDismiss(); app.profiles.edit(profile) }) {
                    Icon(Ph.Edit, contentDescription = "Change ${profile.name}", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                }
            }
        }
        profiles.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Rose, modifier = Modifier.padding(vertical = 6.dp)) }
        if (edits) Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) {
                onDismiss()
                app.profiles.add { app.say(fullText(it)) }
            },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Palette.Text.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) { Icon(Ph.Add, contentDescription = null, modifier = Modifier.size(20.dp)) }
            Text("Add profile", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** "Sync now" and "Sign out" (which asks first), with what came of it. */
@Composable
private fun AccountActions(app: AppViewModel, user: User, onSignedOut: () -> Unit = {}, vm: AccountViewModel = viewModel(key = "account") { AccountViewModel() }) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Asked first: it takes the account's addons and library off this device.
    var signingOut by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { vm.sync() }, enabled = !state.busy, modifier = Modifier.weight(1f)) {
            if (state.busy) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("One moment")
            } else {
                Text("Sync now")
            }
        }
        TextButton(onClick = { signingOut = true }, enabled = !state.busy) { Text("Sign out", color = shade(Palette.Rose)) }
    }
    if (state.synced) Text("Up to date.", style = MaterialTheme.typography.bodySmall, color = Palette.Mint)
    state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Rose) }

    if (signingOut) SignOutQuestion(app, vm, onClose = { signingOut = false }, onSignedOut)
}

@Composable
internal fun SignOutQuestion(app: AppViewModel, vm: AccountViewModel, onClose: () -> Unit, onSignedOut: () -> Unit = {}) {
    Question(
        "Sign out?", "Your downloads stay on this ${if (LocalDesk.current == null) "device" else "computer"}.", yes = "Sign out", no = "Stay signed in", danger = true, onClose = onClose,
    ) {
        vm.logout {
            app.say("Signed out")
            onSignedOut()
        }
    }
}
