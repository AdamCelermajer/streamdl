package dev.streamdl.app.ui.theme

import dev.streamdl.app.ui.desk.DeskFonts
import dev.streamdl.app.ui.desk.DeskLights
import dev.streamdl.app.ui.desk.LocalDesk
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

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
    val Lamp = Color(0xFFFFB54A)

    /** Done: downloaded, installed. */
    var Mint = Color(0xFF6FD4A4)
        private set
    val Rose = Color(0xFFF07178)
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
    outlineVariant = Color(0xFF4A4239),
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

private val Display = FontFamily.SansSerif

private val Type = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontFamily = Display, fontWeight = FontWeight.Black, letterSpacing = (-0.02).em),
        headlineMedium = base.headlineMedium.copy(fontFamily = Display, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em),
        headlineSmall = base.headlineSmall.copy(fontFamily = Display, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.01).em),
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
    with(Type) {
        Typography(
            displayLarge.own(), displayMedium.own(), displaySmall.own(), headlineLarge.own(), headlineMedium.own(), headlineSmall.own(), titleLarge.own(), titleMedium.own(), titleSmall.own(),
            bodyLarge.own(), bodyMedium.own(), bodySmall.own(), labelLarge.own(), labelMedium.own(), labelSmall.own(),
        )
    }
}

/** For a word or two in capitals above something. */
val Overline = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.08.em, lineHeight = 14.sp)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun StreamDlTheme(content: @Composable () -> Unit) {
    val desk = LocalDesk.current != null
    MaterialTheme(colorScheme = if (desk) DeskColors else Colors, typography = if (desk) DeskType else Type, shapes = AppShapes) { if (desk) DeskLights(content) else content() }
}
