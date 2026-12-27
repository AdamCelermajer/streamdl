package dev.streamdl.app.platform

import kotlinx.coroutines.flow.StateFlow

/** Where the app brings itself up to date (a computer: [AppPlatform.updates]). */
interface Updates {
    /** A version newer than this one. Null: none is known. */
    val offer: StateFlow<UpdateOffer?>

    /** The bar about it was closed; it comes back at the next start. */
    val hidden: StateFlow<Boolean>
    fun hide()

    /** Fetches it, ends the app, puts the new version in its place and opens it. Also after an [UpdateOffer.error]. */
    fun install()
}

/**
 * [page]: this copy of the app cannot replace itself, the new version is to be fetched there.
 * [progress]: how much of it is here (0 to 1), once it was asked for. [error]: why it did not work.
 */
data class UpdateOffer(val version: String, val page: String? = null, val progress: Float? = null, val error: String? = null)
