package dev.streamdl.app.live

import dev.streamdl.app.bridge.PosterShape

/**
 * The types of titles. Stremio names four of them ("movie", "series", "channel", "tv"); addons
 * use any word they like, and radio addons even call their stations movies. So a type is only a
 * hint for how a title is shown. Whether something is live is what the player finds ([isLive]).
 */
object Kinds {
    /** Things that are on air. */
    private val ON_AIR = setOf("tv", "radio", "live", "livetv", "live tv", "live_tv", "iptv", "station", "stations")

    /** Things to hear, without a picture. */
    private val LISTEN = setOf("radio", "music", "podcast", "podcasts", "audio", "audiobook", "audiobooks", "station", "stations")

    /** Sound only, and never a clip that has a picture too. */
    private val SOUND_ONLY = LISTEN - setOf("music", "audio")

    private val FILMS = setOf("movie", "series", "anime")

    private fun clean(kind: String) = kind.trim().lowercase()

    /** The name of the type, for a filter ("tv" -> "TV"). A word only its addon knows stays as it is. */
    fun label(kind: String): String = when (clean(kind)) {
        "movie" -> "Movies"
        "tv" -> "TV"
        "livetv", "live tv", "live_tv" -> "Live TV"
        "iptv" -> "IPTV"
        "channel" -> "Channels"
        "podcast" -> "Podcasts"
        "event" -> "Events"
        else -> kind.trim().replaceFirstChar { it.uppercase() }
    }

    /** A film or a series: with an end, a place to resume at and "watched". */
    fun isFilm(kind: String): Boolean = clean(kind) in FILMS

    /** Titles of this type are channels and stations, as a rule. */
    fun isOnAir(kind: String): Boolean = clean(kind) in ON_AIR

    /** "channel": a live channel, or somebody's YouTube channel with its list of videos. */
    fun isChannel(kind: String): Boolean = clean(kind).let { it == "channel" || it == "channels" }

    /** Titles of this type are listened to. */
    fun isForListening(kind: String): Boolean = clean(kind) in LISTEN

    /** ... and have no picture at all. */
    fun isSoundOnly(kind: String): Boolean = clean(kind) in SOUND_ONLY

    /** The picture of such a title is a logo or a cover, not a film poster: it is shown whole. */
    fun hasLogo(kind: String): Boolean = isOnAir(kind) || isChannel(kind) || isForListening(kind)

    /**
     * The cell for a title's picture. Addons for channels often name no shape, which means a
     * film poster to Stremio; a logo gets a square then.
     */
    fun shape(kind: String, shape: PosterShape): PosterShape = if (shape == PosterShape.POSTER && hasLogo(kind)) PosterShape.SQUARE else shape
}
