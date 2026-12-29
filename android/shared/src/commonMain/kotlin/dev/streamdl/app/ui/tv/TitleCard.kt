package dev.streamdl.app.ui.tv

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import coil3.compose.AsyncImage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Letters
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How large lettering is drawn, in dp: all of it has the same area, or a wide one would be a line and a tall one a block. */
internal fun letteringSize(lettering: Lettering, area: Float, mostWide: Float, mostHigh: Float): Pair<Float, Float> {
    val fair = area * if (lettering.filled < 0.2f) 1.12f else if (lettering.filled > 0.5f) 0.86f else 1f
    val width = sqrt(fair * lettering.ratio)
    val height = sqrt(fair / lettering.ratio)
    val less = minOf(1f, mostWide / width, mostHigh / height)
    return width * less to height * less
}

private val Brighter by lazy { ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(1.6f, 1.6f, 1.6f, 1f) }) }
private val InPaper by lazy { ColorFilter.tint(Stage.Paper) }

/** A title's own lettering, without the empty edge its file may have. */
@Composable
internal fun LetteringPicture(lettering: Lettering, name: String, area: Float, mostWide: Dp, mostHigh: Dp, modifier: Modifier = Modifier, tint: Color? = null, onFailed: () -> Unit = {}) {
    val (width, height) = letteringSize(lettering, area, mostWide.value, mostHigh.value)
    val whole = width / (1 - lettering.left - lettering.right)
    val high = height / (1 - lettering.top - lettering.bottom)
    Box(modifier.size(width.dp, height.dp)) {
        AsyncImage(
            imageModel(lettering.source), name,
            Modifier.layout { measurable, _ ->
                val size = measurable.measure(Constraints.fixed(whole.dp.roundToPx(), high.dp.roundToPx()))
                layout(width.dp.roundToPx(), height.dp.roundToPx()) { size.place(-(whole * lettering.left).dp.roundToPx(), -(high * lettering.top).dp.roundToPx()) }
            },
            contentScale = ContentScale.FillBounds, onError = { onFailed() },
            colorFilter = if (tint != null) ColorFilter.tint(tint) else when (lettering.letters) {
                Letters.AsDrawn -> null
                Letters.Brighter -> Brighter
                Letters.InPaper -> InPaper
            },
        )
    }
}

/** A title: in its own lettering, or as a poster would print it. Smaller the more there is to say, and never into the menu. */
@Composable
internal fun TitleName(name: String, lettering: Lettering?, most: Dp = 104.dp) {
    var failed by remember(lettering) { mutableStateOf(false) }
    if (lettering != null && !failed) return LetteringPicture(lettering, name, area = 15_000f, mostWide = 340.dp, mostHigh = most, onFailed = { failed = true })
    val words = name.uppercase()
    val type = MaterialTheme.typography
    val measurer = rememberTextMeasurer()
    val (style, lines) = remember(words, type) {
        listOf(type.displayLarge to 1, type.displaySmall to 2, type.headlineLarge to 2, poster(38, 36) to 2, poster(32, 32) to 2, type.headlineSmall to 3).map { (style, lines) -> posterFor(words, style) to lines }.let { sizes -> sizes.firstOrNull { (style, lines) -> measurer.fits(words, style, lines) } ?: sizes.last() }
    }
    Text(words, Modifier.widthIn(max = NameWidth), style = style, maxLines = lines, overflow = TextOverflow.Ellipsis)
}

private val NameWidth = 400.dp

private fun TextMeasurer.fits(words: String, style: TextStyle, lines: Int): Boolean =
    !measure(words, style, maxLines = lines, constraints = Constraints(maxWidth = (NameWidth.value * 2).roundToInt()), density = androidx.compose.ui.unit.Density(2f)).hasVisualOverflow

/** A channel says its name across the room. */
@Composable
internal fun ChannelTitle(name: String) {
    val words = name.uppercase()
    val measurer = rememberTextMeasurer()
    val large = posterFor(words, poster(84, 72))
    val fits = remember(words) { measurer.measure(words, large, softWrap = false, density = androidx.compose.ui.unit.Density(1f)).size.width <= 500 }
    Text(words, Modifier.widthIn(max = 500.dp), style = if (fits) large else posterFor(words, poster(60, 52)), maxLines = if (fits) 1 else 2, overflow = TextOverflow.Ellipsis)
}

/** That it is on now, its group, and whether it is sharp. */
@Composable
private fun LiveFacts(front: Front) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
    val style = MaterialTheme.typography.labelMedium
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).drawBehind { drawCircle(Stage.Lamp) })
        Text("Live", style = style, maxLines = 1)
    }
    front.facts.forEach { Text(it, style = style, maxLines = 1) }
    channelName(front.name).quality?.let { QualityTag(it) }
}

/** HD, 4K: a hairline around small capitals. */
@Composable
internal fun QualityTag(text: String) = Text(
    text, Modifier.border(1.dp, Stage.Paper.copy(alpha = 0.42f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp), style = poster(16, 20, 600).copy(letterSpacing = 0.03.em), color = Color(0xFFDDD5CA), maxLines = 1,
)

/** "181 min" as people say it. */
internal fun hours(fact: String): String {
    val minutes = Regex("(\\d{2,3}) ?min").matchEntire(fact.trim())?.groupValues?.get(1)?.toInt() ?: return fact
    return if (minutes < 60) fact else listOfNotNull("${minutes / 60} h", (minutes % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
}

/** Year, length, kind: words with room between them, the rating last behind its star. [soft]: after the first, in a lower voice. */
@Composable
internal fun Facts(facts: List<String>, rating: String?, modifier: Modifier = Modifier, soft: String? = null) {
    if (facts.isEmpty() && rating == null) return
    @Suppress("NAME_SHADOWING") val facts = facts.map(::hours)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        val style = MaterialTheme.typography.labelMedium
        facts.forEachIndexed { i, fact ->
            Text(fact, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (i == 0 && soft != null) Text(soft, Modifier.weight(1f, fill = false), style = style, color = Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (rating != null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(House.star, contentDescription = "Rated", tint = shade(Stage.Lamp), modifier = Modifier.size(15.dp))
            Text(rating, style = style, maxLines = 1)
            Text("IMDb", style = style, color = Stage.Mid, maxLines = 1)
        }
    }
}

private val BlankLines = Regex("\\s*\\n\\s*")
private val SentenceEnd = Regex("[.!?…][\"”’)]*(?=\\s|$)")

/** As much of [text] as [lines] hold: to the end of a sentence if one ends late enough, else to a whole word. */
internal fun cutAt(text: String, fits: Int): String {
    if (fits >= text.length) return text
    val part = text.take(fits)
    val sentence = SentenceEnd.findAll(part).lastOrNull { it.range.last + 1 >= fits * 6 / 10 && it.range.last + 1 < part.length }
    if (sentence != null) return part.take(sentence.range.last + 1)
    return part.dropLast(2).substringBeforeLast(' ').trimEnd(',', ';', ':', '-', '.', ' ') + "…"
}

/** A description in a few whole lines. */
@Composable
internal fun Description(text: String, lines: Int, width: Dp, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyMedium
    val measurer = rememberTextMeasurer()
    val clean = remember(text) { text.trim().replace(BlankLines, " ") }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val shown = remember(clean, lines, width) {
        val laid = measurer.measure(clean, style, maxLines = lines, constraints = Constraints(maxWidth = with(density) { width.roundToPx() }), density = density)
        if (!laid.hasVisualOverflow) clean else cutAt(clean, laid.getLineEnd(lines - 1))
    }
    Text(shown, modifier.width(width), style = style, color = Stage.Read, maxLines = lines, overflow = TextOverflow.Ellipsis)
}

/** Under the title. */
@Composable
internal fun FactsAndText(said: Said) {
    val front = said.front
    Column(Modifier.widthIn(max = 440.dp)) {
        if (front.onAir && !Kinds.isForListening(front.kind)) LiveFacts(front) else Facts(front.facts, front.rating, soft = front.episode)
        if (said.text && !front.description.isNullOrBlank()) Description(front.description, said.lines, said.width, Modifier.padding(top = 9.dp))
    }
}
