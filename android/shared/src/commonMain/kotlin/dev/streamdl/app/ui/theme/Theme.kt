package dev.streamdl.app.ui.theme

import dev.streamdl.app.ui.desk.DeskFonts
import dev.streamdl.app.ui.desk.DeskLights
import dev.streamdl.app.ui.desk.LocalDesk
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

/**
 * StreamDL palette. By touch: warm dark surfaces, the colour of a room lit by one lamp, and that lamp's amber for what can be
 * done. On a computer ([onComputers]) the app is without a colour of its own, what can be done is white, and the lamp shines
 * only on what was watched.
 */
object Palette {
    var Ink = Color(0xFF080706)
        private set
    var Night = Color(0xFF12100E)
        private set
    var Slate = Color(0xFF1B1815)
        private set
    var SlateHigh = Color(0xFF26211D)
        private set

    /** Lines that only divide, and the empty part of a bar. */
    var Line = Color(0xFF2E2924)
        private set

    /** Around what can be tapped or typed in. */
    var Outline = Color(0xFF6B6054)
        private set

    /** What can be done, and what is chosen. */
    var Amber = Color(0xFFFFB54A)
        private set
    var AmberDeep = Color(0xFF2C1E08)
        private set

    /** On [Amber]. */
    var OnAmber = Color(0xFF1A1100)
        private set

    /** How far something was watched. */
    var Lamp = Color(0xFFFFB54A)
        private set

    /** Done: downloaded, installed. */
    var Mint = Color(0xFF6FD4A4)
        private set
    var Rose = Color(0xFFF07178)
        private set
    var Text = Color(0xFFF5F1EB)
        private set
    var TextDim = Color(0xFFB8B0A4)
        private set
    var TextFaint = Color(0xFF948B80)
        private set

    /** Called once, before anything is drawn. */
    fun onComputers() {
        Ink = Color(0xFF151516)
        Night = Color(0xFF1A1A1C)
        Slate = Color(0xFF222224)
        SlateHigh = Color(0xFF2C2C2F)
        Line = Color(0xFF333335)
        Outline = Color(0xFF79787A)
        Text = Color(0xFFF3F2EF)
        TextDim = Color(0xFFABAAA8)
        TextFaint = Color(0xFF8A8987)
        Amber = Text
        AmberDeep = Color(0xFF38383B)
        OnAmber = Ink
        Mint = Text
    }

    /** The same on a television: the tones of its room ([Stage]). */
    fun onTelevision() {
        fun light(alpha: Float) = Stage.Paper.copy(alpha = alpha).compositeOver(Stage.Room)
        Ink = Stage.Room
        Night = Stage.Room
        Slate = Stage.Card
        SlateHigh = Stage.Panel
        Line = light(0.2f)
        Outline = light(0.5f)
        Amber = Stage.Lamp
        AmberDeep = Color(0xFF3A2A1D)
        OnAmber = Stage.Ink
        Lamp = Stage.Lamp
        Rose = Color(0xFFFF9C9C)
        Text = Stage.Paper
        TextDim = Stage.Mid
        TextFaint = Stage.Dim
    }
}

private val Colors by lazy { darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Palette.OnAmber,
    primaryContainer = Palette.AmberDeep,
    onPrimaryContainer = Palette.Amber,
    secondary = Palette.Amber,
    onSecondary = Palette.OnAmber,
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
) }

/** A computer's screen is often dim or in a bright room: the edge of what can be clicked is easier to see. */
private val DeskColors by lazy { Colors.copy(outlineVariant = Color(0xFF5C5B5D)) }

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

/** The same sizes in the computer's own letters. */
private val DeskType by lazy {
    fun TextStyle.own() = copy(fontFamily = DeskFonts.text, letterSpacing = 0.sp)
    with(PhoneType) {
        Typography(
            displayLarge.own(), displayMedium.own(), displaySmall.own(), headlineLarge.own(), headlineMedium.own(), headlineSmall.own(), titleLarge.own(), titleMedium.own(), titleSmall.own(),
            bodyLarge.own(), bodyMedium.own(), bodySmall.own(), labelLarge.own(), labelMedium.own(), labelSmall.own(),
        )
    }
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
    val desk = LocalDesk.current != null
    if (!onTv) return MaterialTheme(colorScheme = if (desk) DeskColors else Colors, typography = if (desk) DeskType else PhoneType, shapes = AppShapes) { if (desk) DeskLights(content) else content() }
    // The type is made once: with the first theme, when the platform is there.
    val type = remember { tvType() }
    MaterialTheme(colorScheme = Colors, typography = type, shapes = TvShapes) {
        CompositionLocalProvider(LocalRippleThemeConfiguration provides RemoteRing, LocalRippleConfiguration provides RemoteMarks, LocalContentColor provides Stage.Paper, content = content)
    }
}
