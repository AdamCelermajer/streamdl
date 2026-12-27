package dev.streamdl.app.ui.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.ui.desk.DeskFonts

/** One for each profile of the account, in their order. */
private val Colors = listOf(0xFF5B7A8C, 0xFF6F7D4E, 0xFF8C5F4A, 0xFF7A5C86, 0xFF4F8177, 0xFF8C7A45).map { Color(it) }

/** The profile's picture, or its first letter on a colour of its own. Says nothing by itself. */
@Composable
internal fun ProfileFace(profile: Profile, all: List<Profile>, size: Dp, modifier: Modifier = Modifier) {
    val place = all.indexOfFirst { it.id == profile.id }.coerceAtLeast(0)
    Box(modifier.size(size).clip(CircleShape).background(Colors[place % Colors.size]).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
            // (Large, it is set as the name beside it.)
            val large = size > 60.dp
            Text(initialOf(profile.name), color = Color.White, fontFamily = if (large) DeskFonts.poster else null, fontWeight = FontWeight.Bold, fontSize = (size.value * if (large) 0.56f else 0.46f).sp)
        }
        // Over the letter: it stays when no picture can be loaded.
        pictureOf(profile)?.let { AsyncImage(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** Stremio has twelve pictures to choose from. */
internal fun pictureOf(profile: Profile): String? =
    profile.picture ?: profile.avatar?.takeIf { it in 0..11 }?.let { "https://www.stremio.com/images/avatars/avatar-$it.png" }
