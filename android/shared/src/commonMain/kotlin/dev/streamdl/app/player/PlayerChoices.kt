package dev.streamdl.app.player

/** A track, by what tells it from the others of its kind in a file. */
data class TrackChoice(val language: String?, val label: String?)

/** What was chosen in the player by hand, and goes on with the next episode. */
data class PlayerChoices(
    val speed: Float = 1f,
    /** Null: not chosen ("Auto"). */
    val audio: TrackChoice? = null,
    /** Its language is remembered for every video ([PlayerPrefs.subtitleLanguage]); this tells "English" from "English SDH". */
    val subtitle: TrackChoice? = null,
)

/**
 * The [PlayerChoices] on their way to another player: when the next episode's stream is chosen
 * in the list, or "Try again" opens a new player. In memory only; main thread only.
 */
object CarriedChoices {
    private var video: Pair<String, String>? = null
    private var choices = PlayerChoices()

    fun keepFor(metaId: String, videoId: String, choices: PlayerChoices) {
        video = metaId to videoId
        this.choices = choices
    }

    fun of(metaId: String, videoId: String): PlayerChoices = if (video == metaId to videoId) choices else PlayerChoices()
}

private fun same(a: String?, b: String?) = !a.isNullOrBlank() && a.equals(b, ignoreCase = true)

/** The place in [tracks] of the one with the language and the name of [wanted]. */
fun sameTrack(wanted: TrackChoice, tracks: List<TrackChoice>): Int? =
    tracks.indexOfFirst { same(it.label, wanted.label) && it.language.orEmpty().equals(wanted.language.orEmpty(), ignoreCase = true) }.takeIf { it >= 0 }

/** [sameTrack], or else the first one in the language of [wanted]. */
fun similarTrack(wanted: TrackChoice, tracks: List<TrackChoice>): Int? =
    sameTrack(wanted, tracks) ?: tracks.indexOfFirst { same(it.language, wanted.language) }.takeIf { it >= 0 }
