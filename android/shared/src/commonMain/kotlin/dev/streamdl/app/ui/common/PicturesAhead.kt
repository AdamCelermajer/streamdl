package dev.streamdl.app.ui.common

import androidx.compose.foundation.lazy.LazyListDefaults
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridDefaults
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import dev.streamdl.app.platform.Platform

// Pictures that are fetched before they are looked at.

/** A screen of what comes next, and half a one of what was there: a picture is asked for when its place is made. */
private val Ahead = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f)

/** What a list of pictures keeps ready beside what is seen. */
@Composable
fun picturesAhead(state: LazyListState): LazyLayoutCacheWindow = if (Platform.current.picturesAhead) Ahead else LazyListDefaults.cacheWindow(state)

@Composable
fun picturesAhead(state: LazyGridState): LazyLayoutCacheWindow = if (Platform.current.picturesAhead) Ahead else LazyGridDefaults.cacheWindow(state)
