package dev.streamdl.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.DropdownMenuItem
import dev.streamdl.app.ui.common.Menu
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.theme.Palette

// Where a title's page leads: a genre to Discover, a person to a search, a similar title to its
// page; IMDb and Share in the menu at the top.

/** Name -> address, of one kind of name ("genres", "cast", "directors", "similar"). */
internal fun MetaDetail.linksOf(vararg categories: String): Map<String, String> =
    links.filter { it.category in categories }.associate { it.name to it.url }

/** "Cast: A, B, C": those of [names] with an address in [links] can be tapped, and are a little brighter ([linkColor]). */
internal fun namesText(label: String, names: List<String>, separator: String, links: Map<String, String>, linkColor: Color, onOpen: (String) -> Unit): AnnotatedString =
    buildAnnotatedString {
        append(label)
        names.forEachIndexed { i, name ->
            if (i > 0) append(separator)
            val url = links[name]
            if (url == null) append(name)
            else withLink(LinkAnnotation.Clickable(name, TextLinkStyles(SpanStyle(color = linkColor))) { onOpen(url) }) { append(name) }
        }
    }

@Composable
internal fun Names(
    names: List<String>, links: Map<String, String>, style: TextStyle, color: Color,
    label: String = "", separator: String = ", ", linkColor: Color = Palette.TextDim, maxLines: Int = 2,
) {
    if (names.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    val text = remember(names, links, label) { namesText(label, names, separator, links, linkColor) { uriHandler.openOutside(it) } }
    Text(text, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** A button on the picture at the top: a circle of 40 dp in what a finger needs. */
@Composable
internal fun OverPicture(icon: ImageVector, spoken: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(48.dp).clip(CircleShape).clickable(interactionSource = null, indication = markIn(CircleShape), role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).background(Palette.Ink.copy(alpha = 0.5f), CircleShape), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = spoken) }
    }
}

/** At the top right of the page, like Back at the left. Nothing when there is no page to open or send. */
@Suppress("DEPRECATION") // LocalClipboard takes no plain text on every platform.
@Composable
internal fun TitleMenu(meta: MetaDetail, modifier: Modifier = Modifier) {
    val imdb = meta.imdbUrl
    val share = meta.shareUrl
    val clipboard = LocalClipboardManager.current
    if (imdb == null && share == null) return
    val uriHandler = LocalUriHandler.current
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OverPicture(Icons.Rounded.MoreVert, "More") { open = true }
        Menu(expanded = open, onDismiss = { open = false }) {
            if (imdb != null) {
                DropdownMenuItem(text = { Text("Open on IMDb") }, onClick = {
                    open = false
                    uriHandler.openOutside(imdb)
                })
            }
            if (share != null) {
                val send = Platform.current.canShare
                DropdownMenuItem(text = { Text(if (send) "Share" else "Copy link") }, onClick = {
                    open = false
                    if (send) Platform.current.share(shareText(meta.name, meta.year, share)) else clipboard.setText(AnnotatedString(share))
                })
            }
        }
    }
}

/** What is sent: "Sintel (2010)" and its page. */
internal fun shareText(name: String, year: Int?, url: String): String = name + (year?.let { " ($it)" } ?: "") + "\n" + url
