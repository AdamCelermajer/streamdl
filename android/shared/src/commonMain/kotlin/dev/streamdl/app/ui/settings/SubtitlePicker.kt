package dev.streamdl.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.player.languageName
import dev.streamdl.app.player.languageTag
import dev.streamdl.app.player.nativeLanguageName
import dev.streamdl.app.player.subtitleLanguages
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Sheet
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.PanelRow
import dev.streamdl.app.ui.tv.SidePanel

/** "Română, English", "Română, English +2", "Off". */
internal fun languagesLabel(chosen: List<String>): String =
    if (chosen.isEmpty()) "Off" else chosen.take(2).joinToString { nativeLanguageName(it).orEmpty() } + if (chosen.size > 2) " +${chosen.size - 2}" else ""

/** What stands at the top when the list opens: what is chosen, then what is likely to be. */
internal fun languagesFor(chosen: List<String>, device: String): List<String> =
    (chosen + listOf(languageTag(device), "en").filter { it in subtitleLanguages } + subtitleLanguages).distinct()

/** By its own name, its English one or its code. */
internal fun isFound(language: String, words: String): Boolean = words.trim().lowercase().let { word ->
    word.isEmpty() || language == word || listOf(nativeLanguageName(language), languageName(language)).any { word in it.orEmpty().lowercase() }
}

/** The languages of the subtitles that go with each download: as many as one likes. */
@Composable
internal fun SubtitlePicker(chosen: List<String>, onChange: (List<String>) -> Unit, onClose: () -> Unit) {
    // (Nothing changes its place while one looks at it.)
    val all = remember { languagesFor(chosen, Locale.current.language) }
    fun toggle(language: String) = onChange(if (language in chosen) chosen - language else chosen + language)
    fun english(language: String) = languageName(language).takeIf { it != nativeLanguageName(language) }
    if (onTv) {
        SidePanel("Subtitles", onClose, scrolls = false) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                item(key = "") { PanelRow("Off", { onChange(emptyList()) }, chosen = chosen.isEmpty(), begins = chosen.isEmpty()) }
                items(all, key = { it }) { one ->
                    PanelRow(nativeLanguageName(one).orEmpty(), { toggle(one) }, value = english(one), chosen = one in chosen, begins = one == chosen.firstOrNull())
                }
            }
        }
        return
    }
    var words by remember { mutableStateOf("") }
    val found = remember(words) { all.filter { isFound(it, words) } }
    val list = rememberLazyListState()
    Sheet(onClose) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding()) {
            Text("Subtitles", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = Palette.Text)
            Find(words, Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp)) { words = it }
            LazyColumn(Modifier.weight(1f).scrolls(list), list, contentPadding = PaddingValues(bottom = 24.dp)) {
                if (words.isBlank()) item(key = "") { LanguageLine("Off", null, chosen.isEmpty(), first = true) { onChange(emptyList()) } }
                items(found, key = { it }) { one ->
                    LanguageLine(nativeLanguageName(one).orEmpty(), english(one), one in chosen, first = words.isNotBlank() && one == found.first()) { toggle(one) }
                }
            }
        }
    }
}

@Composable
private fun LanguageLine(name: String, english: String?, on: Boolean, first: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().drawBehind { if (!first) drawRect(Palette.Line, Offset(24.dp.toPx(), 0f), size.copy(width = size.width - 48.dp.toPx(), height = 1.dp.toPx())) }
        .toggleable(on, role = Role.Checkbox) { onClick() }.heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(
        name, Modifier.weight(1f), color = if (on) Palette.Amber else Palette.Text, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    if (english != null) Text(english, color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    Box(Modifier.size(22.dp)) { if (on) Icon(Icons.Rounded.Check, contentDescription = null, Modifier.size(22.dp), tint = Palette.Amber) }
}

@Composable
private fun Find(words: String, modifier: Modifier, onWords: (String) -> Unit) {
    // At a keyboard one types at once. (On a phone the keyboard would cover the list.)
    val focus = remember { FocusRequester() }
    val desk = LocalDesk.current != null
    LaunchedEffect(Unit) { if (desk) focus.requestFocus() }
    BasicTextField(
        words, onWords, modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search" }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Text), cursorBrush = SolidColor(Palette.Amber), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { inner ->
            Row(
                Modifier.background(Palette.SlateHigh, CircleShape).heightIn(min = 46.dp).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, Modifier.size(20.dp), tint = Palette.TextDim)
                Box(Modifier.weight(1f)) {
                    if (words.isEmpty()) Text("Search", style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim)
                    inner()
                }
            }
        },
    )
}
