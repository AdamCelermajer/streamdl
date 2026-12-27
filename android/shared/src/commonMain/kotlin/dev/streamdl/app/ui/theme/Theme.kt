package dev.streamdl.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalRippleThemeConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.RippleThemeConfiguration
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.onTv

/** StreamDL palette: warm dark surfaces, the colour of a room lit by one lamp, and that lamp's amber for what can be done. */
object Palette {
    /** On a television: the tones of its room ([Stage]). */
    private fun tone(phone: Color, tv: Color): Color = if (onTv) tv else phone
    private fun light(phone: Color, alpha: Float): Color = if (onTv) Stage.Paper.copy(alpha = alpha).compositeOver(Stage.Room) else phone

    val Ink get() = tone(Color(0xFF080706), Stage.Room)
    val Night get() = tone(Color(0xFF12100E), Stage.Room)
    val Slate get() = tone(Color(0xFF1B1815), Stage.Card)
    val SlateHigh get() = tone(Color(0xFF26211D), Stage.Panel)

    /** Lines that only divide, and the empty part of a bar. */
    val Line get() = light(Color(0xFF2E2924), 0.2f)

    /** Around what can be tapped or typed in. */
    val Outline get() = light(Color(0xFF6B6054), 0.5f)
    val Amber get() = tone(Color(0xFFFFB54A), Stage.Lamp)
    val AmberDeep get() = tone(Color(0xFF2C1E08), Color(0xFF3A2A1D))

    /** Done: downloaded, installed. */
    val Mint = Color(0xFF6FD4A4)
    val Rose get() = if (onTv) Color(0xFFFF9C9C) else Color(0xFFF07178)
    val Text get() = if (onTv) Stage.Paper else Color(0xFFF5F1EB)
    val TextDim get() = tone(Color(0xFFB8B0A4), Stage.Mid)
    val TextFaint get() = tone(Color(0xFF948B80), Stage.Dim)
}

private fun colors() = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = if (onTv) Stage.Ink else Color(0xFF1A1100),
    primaryContainer = Palette.AmberDeep,
    onPrimaryContainer = Palette.Amber,
    secondary = Palette.Amber,
    onSecondary = if (onTv) Stage.Ink else Color(0xFF1A1100),
    secondaryContainer = Palette.AmberDeep,
    onSecondaryContainer = Palette.Amber,
    tertiary = Palette.Mint,
    onTertiary = Color(0xFF00281A),
    background = Palette.Ink,
    onBackground = Palette.Text,
    surface = Palette.Ink,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Slate,
    onSurfaceVariant = Palette.TextDim,
    surfaceContainerLowest = Palette.Ink,
    surfaceContainerLow = Palette.Night,
    surfaceContainer = Palette.Night,
    surfaceContainerHigh = Palette.Slate,
    surfaceContainerHighest = Palette.SlateHigh,
    outline = Palette.Outline,
    outlineVariant = if (onTv) Palette.Line else Color(0xFF4A4239),
    error = Palette.Rose,
    onError = Color(0xFF2B0606),
    errorContainer = Color(0xFF3A1614),
    onErrorContainer = Palette.Rose,
    scrim = Color(0xCC000000),
    // Snackbars: a raised dark surface with an amber action, not Material's light grey.
    inverseSurface = Palette.SlateHigh,
    inverseOnSurface = Palette.Text,
    inversePrimary = Palette.Amber,
)

private val PhoneType = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, letterSpacing = (-0.02).em),
        headlineMedium = base.headlineMedium.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em),
        headlineSmall = base.headlineSmall.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.01).em),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        // Years, sizes, speeds: figures of one width, so that they do not tremble while they count.
        labelSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.01.em, lineHeight = 16.sp, fontFeatureSettings = "tnum"),
    )
}

/**
 * Read from three metres away: nothing under 14 sp. A narrow poster face says names, numbers and headings, the other
 * what is read as a sentence.
 */
private fun tvType(): Typography {
    fun poster(size: Int, line: Int, weight: Int = 700) = TextStyle(fontFamily = PosterFace, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight))
    fun words(size: Int, line: Int, weight: Int) = TextStyle(fontFamily = SentenceFace, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight))
    return Typography(
        displayLarge = poster(60, 52), displayMedium = poster(52, 45), displaySmall = poster(48, 41),
        headlineLarge = poster(44, 38), headlineMedium = poster(34, 36), headlineSmall = poster(26, 28, 600),
        titleLarge = poster(26, 30, 600), titleMedium = words(17, 22, 600), titleSmall = words(16, 20, 600),
        bodyLarge = words(16, 23, 400), bodyMedium = words(15, 22, 400), bodySmall = words(14, 19, 400),
        labelLarge = words(16, 20, 600), labelMedium = words(15, 20, 600),
        labelSmall = words(14, 19, 500).copy(fontFeatureSettings = "tnum"),
    )
}

private val SentenceFace: FontFamily get() = Platform.current.lettering ?: FontFamily.SansSerif
private val PosterFace: FontFamily get() = Platform.current.posterLettering ?: FontFamily.SansSerif

/** The narrow face in a size of its own: a number on a picture, the names under a film, the clock. */
fun poster(size: Int, line: Int, weight: Int = 700): TextStyle = TextStyle(fontFamily = PosterFace, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight))

/** It has Latin and Cyrillic letters. */
private fun inPosterFace(letter: Char): Boolean = !letter.isLetter() || letter.code < 0x370 || letter.code in 0x400..0x52F || letter.code in 0x1E00..0x1EFF

/** [style] for [text]: in the system's face where the narrow one lacks a letter, so that no word is of two faces. That one is wider, and so smaller. */
fun posterFor(text: String, style: TextStyle): TextStyle =
    if (text.all(::inPosterFace)) style else style.copy(fontFamily = FontFamily.SansSerif, fontSize = style.fontSize * 0.72f, fontWeight = FontWeight.Bold)

private val PhoneColors by lazy { colors() }

/** For a word or two in capitals above something. */
val Overline = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.08.em, lineHeight = 14.sp)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val TvShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(12.dp),
)

/**
 * Material marks what has the focus with a tenth of white, which nobody sees from a sofa. On a
 * television it is a ring: light, with a dark one inside it, so that it also shows on an amber button.
 */
@OptIn(ExperimentalMaterial3Api::class)
private val RemoteMarks by lazy { RippleConfiguration(focus = RippleConfiguration.Focus.InsetRing(outerStrokeColor = Stage.Paper, innerStrokeColor = Stage.Room)) }

@OptIn(ExperimentalMaterial3Api::class)
private val RemoteRing = RippleThemeConfiguration(RippleThemeConfiguration.Focus.InsetRing(outerStrokeInset = 0.dp, outerStrokeWidth = 3.dp, innerStrokeInset = 3.dp, innerStrokeWidth = 2.dp))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamDlTheme(content: @Composable () -> Unit) {
    if (!onTv) return MaterialTheme(colorScheme = PhoneColors, typography = PhoneType, shapes = AppShapes, content = content)
    // The type is made once: with the first theme, when the platform is there.
    val type = remember { tvType() }
    MaterialTheme(colorScheme = remember { colors() }, typography = type, shapes = TvShapes) {
        CompositionLocalProvider(LocalRippleThemeConfiguration provides RemoteRing, LocalRippleConfiguration provides RemoteMarks, LocalContentColor provides Stage.Paper, content = content)
    }
}
