package dev.streamdl.app.player

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

@Composable
actual fun MenuBackHandler(onBack: () -> Unit) = BackHandler(onBack = onBack)
