package dev.streamdl.app.ui.desk

import dev.streamdl.app.ui.common.onTv
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/** Pulling the page down asks for it again. The wheel does not pull: there it is F5. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshBox(isRefreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (LocalDesk.current == null) {
        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = modifier, enabled = !onTv, content = content)
        return
    }
    OnDeskKey(DeskKeys.refresh) { onRefresh() }
    val state = rememberPullToRefreshState()
    LaunchedEffect(isRefreshing) { if (isRefreshing) state.animateToThreshold() else state.animateToHidden() }
    Box(modifier) {
        content()
        if (isRefreshing || state.isAnimating) PullToRefreshDefaults.Indicator(state, isRefreshing, Modifier.align(Alignment.TopCenter))
    }
}
