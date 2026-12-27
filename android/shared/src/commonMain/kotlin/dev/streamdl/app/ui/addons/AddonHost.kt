package dev.streamdl.app.ui.addons

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.AppLink
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * The addon parts that belong to no one screen: what [AppLinks] asks for is opened, the install
 * sheet and the question before a removal are shown over whatever is there. Once, in the app's root.
 * [open] pushes a page, [goTab] changes the tab (routes of [Routes]).
 */
@Composable
fun AddonHost(app: AppViewModel, addons: AddonsViewModel, open: (String) -> Unit, goTab: (String) -> Unit) {
    val link by AppLinks.pending.collectAsStateWithLifecycle()
    LaunchedEffect(link) {
        val text = link ?: return@LaunchedEffect
        try {
            openLink(addons.parse(text), app, addons, open, goTab)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            app.say("This link could not be opened: ${t.userMessage()}")
        }
        // Last: it is what this effect runs for.
        AppLinks.taken(text)
    }
    val browse by AppLinks.browse.collectAsStateWithLifecycle()
    // On a computer the installed addons are one page, and those to install from another.
    val desk = LocalDesk.current != null
    LaunchedEffect(browse) {
        val request = browse ?: return@LaunchedEffect
        open(if (desk) Routes.addAddon(request.provides?.name) else Routes.addons(request.provides?.name))
        AppLinks.browse.value = null
    }

    AddonSheet(app, addons)
    RemoveAddonDialog(app, addons)
}

private suspend fun openLink(link: AppLink, app: AppViewModel, addons: AddonsViewModel, open: (String) -> Unit, goTab: (String) -> Unit) {
    when (link) {
        // Only looked at: the user installs it, or not.
        is AppLink.Addon -> addons.show(link.url, link.host)
        is AppLink.Title -> {
            AppLinks.video.value = link.videoId?.let { LinkedVideo(link.metaId, it) }
            open(Routes.detail(link.kind, link.metaId))
        }
        is AppLink.Search -> {
            AppLinks.search.value = link.query
            open(Routes.SEARCH)
        }
        is AppLink.Discover -> {
            val addonUrl = link.addonUrl
            if (addonUrl != null) {
                val core = CoreProvider.await()
                val catalog = withContext(ioDispatcher) { core.discoverCatalogs() }
                    .firstOrNull { it.addonUrl == addonUrl && it.kind == link.kind && it.catalogId == link.catalogId }
                if (catalog == null) {
                    // Never asked of an addon the user did not install.
                    app.say("The addon of this link is not installed.")
                    return
                }
                app.pendingDiscover.value = DiscoverQuery(catalog.addonUrl, catalog.catalogId, catalog.kind, link.genre, 0)
            }
            goTab(Routes.DISCOVER)
        }
        AppLink.Library -> goTab(Routes.LIBRARY)
        AppLink.Settings -> goTab(Routes.SETTINGS)
        AppLink.Home -> goTab(Routes.HOME)
        AppLink.Addons -> open(Routes.addons(null))
        is AppLink.Unsupported -> app.say(link.reason)
    }
}

/** Removing an addon asks first, like deleting a download does. */
@Composable
private fun RemoveAddonDialog(app: AppViewModel, addons: AddonsViewModel) {
    val removing by addons.removing.collectAsStateWithLifecycle()
    val user by app.user.collectAsStateWithLifecycle()
    val addon: Addon = removing ?: return
    AlertDialog(
        onDismissRequest = { addons.askRemove(null) },
        title = { Text("Remove ${addon.name}?") },
        text = if (user != null) ({ Text("It is removed on all your devices.") }) else null,
        confirmButton = {
            TextButton(onClick = {
                addons.askRemove(null)
                addons.remove(addon)
            }) { Text("Remove", color = Palette.Rose) }
        },
        dismissButton = { TextButton(onClick = { addons.askRemove(null) }) { Text("Keep", color = Palette.TextDim) } },
        containerColor = Palette.Slate,
    )
}
