package dev.streamdl.app.ui.theme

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

/** StreamDL palette: ink-blue night surfaces, a warm amber for actions, a cool cyan for transfers. */
object Palette {
    val Ink = Color(0xFF090B10)
    val Night = Color(0xFF0F131B)
    val Slate = Color(0xFF171C27)
    val SlateHigh = Color(0xFF202737)
    val Line = Color(0xFF2B3345)
    val Amber = Color(0xFFFFB54A)
    val AmberDeep = Color(0xFF2E2108)
    val Cyan = Color(0xFF5CD6FF)
    val Mint = Color(0xFF6BE6B0)
    val Rose = Color(0xFFFF7A85)
    val Text = Color(0xFFF1F3F8)
    val TextDim = Color(0xFFA3ABBD)
    val TextFaint = Color(0xFF6C7488)
}

private val Colors = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Color(0xFF231700),
    primaryContainer = Palette.AmberDeep,
    onPrimaryContainer = Palette.Amber,
    secondary = Palette.Cyan,
    onSecondary = Color(0xFF00222E),
    secondaryContainer = Color(0xFF10303C),
    onSecondaryContainer = Palette.Cyan,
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
    outline = Palette.Line,
    outlineVariant = Palette.Line,
    error = Palette.Rose,
    onError = Color(0xFF2B0007),
    errorContainer = Color(0xFF3A1218),
    onErrorContainer = Palette.Rose,
    scrim = Color(0xCC000000),
    // Snackbars: a raised dark surface with an amber action, not Material's light grey.
    inverseSurface = Palette.SlateHigh,
    inverseOnSurface = Palette.Text,
    inversePrimary = Palette.Amber,
)

private val Display = FontFamily.SansSerif

private val Type = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontFamily = Display, fontWeight = FontWeight.Black, letterSpacing = (-0.02).em),
        headlineMedium = base.headlineMedium.copy(fontFamily = Display, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em),
        headlineSmall = base.headlineSmall.copy(fontFamily = Display, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.01).em),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.08.em, lineHeight = 14.sp),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun StreamDlTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type, shapes = AppShapes, content = content)
}
