package dev.streamdl.app.ui.theme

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

/** StreamDL palette: warm dark surfaces, the colour of a room lit by one lamp, and that lamp's amber for what can be done. */
object Palette {
    val Ink = Color(0xFF080706)
    val Night = Color(0xFF12100E)
    val Slate = Color(0xFF1B1815)
    val SlateHigh = Color(0xFF26211D)

    /** Lines that only divide, and the empty part of a bar. */
    val Line = Color(0xFF2E2924)

    /** Around what can be tapped or typed in. */
    val Outline = Color(0xFF6B6054)
    val Amber = Color(0xFFFFB54A)
    val AmberDeep = Color(0xFF2C1E08)

    /** Done: downloaded, installed. */
    val Mint = Color(0xFF6FD4A4)
    val Rose = Color(0xFFF07178)
    val Text = Color(0xFFF5F1EB)
    val TextDim = Color(0xFFB8B0A4)
    val TextFaint = Color(0xFF948B80)
}

private val Colors = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Color(0xFF1A1100),
    primaryContainer = Palette.AmberDeep,
    onPrimaryContainer = Palette.Amber,
    secondary = Palette.Amber,
    onSecondary = Color(0xFF1A1100),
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
)

/** A computer's screen is often dim or in a bright room: the edge of what can be clicked is easier to see. */
private val DeskColors = Colors.copy(outlineVariant = Color(0xFF665B4F))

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
    MaterialTheme(colorScheme = if (desk) DeskColors else Colors, typography = Type, shapes = AppShapes) { if (desk) DeskLights(content) else content() }
}
