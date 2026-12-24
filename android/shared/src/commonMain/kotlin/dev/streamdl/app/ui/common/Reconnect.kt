package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A screen whose content could not be loaded ([failed]) loads it again by itself when the
 * connection is there: when it comes back, and when the screen is shown again with a
 * connection (a return to its tab). The core hears of a new network on a path of its own and
 * the network needs a moment: a short wait first, and one more try 3 s later if the first was
 * too early. Not more: an error that stays is shown with its "Try again" button.
 *
 * [busy]: a load is running (the retry waits for its end). Returns true while the first retry
 * is pending, so the screen can show a spinner instead of an error the user need not read.
 */
@Composable
fun retryOnReconnect(online: Boolean, failed: Boolean, busy: Boolean, retry: () -> Unit): Boolean {
    var pending by remember { mutableStateOf(false) }
    val isFailed by rememberUpdatedState(failed)
    val isBusy by rememberUpdatedState(busy)
    val doRetry by rememberUpdatedState(retry)
    LaunchedEffect(online) {
        pending = false
        if (!online) return@LaunchedEffect
        for ((i, wait) in longArrayOf(500, 3_000).withIndex()) {
            if (!isFailed) break
            pending = i == 0
            try {
                delay(wait)
            } finally {
                pending = false
            }
            if (!isFailed || isBusy) break
            doRetry()
            // The load starts (busy), then ends: failed again or not.
            withTimeoutOrNull(2_000) { snapshotFlow { isBusy }.first { it } }
            snapshotFlow { isBusy }.first { !it }
        }
    }
    return pending
}
