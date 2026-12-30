package dev.streamdl.app.player

import dev.streamdl.app.platform.KeyValueStore

/** Subtitle text size, as a factor of Media3's default size. */
enum class SubtitleSize(val label: String, val scale: Float, val spoken: String) {
    S("S", 0.75f, "small"),
    M("M", 1f, "medium"),
    L("L", 1.3f, "large"),
    XL("XL", 1.65f, "extra large"),
}

/** How subtitles are drawn. [background]: a dark box behind the text; without it, an outline. */
data class SubtitleStyle(val size: SubtitleSize = SubtitleSize.M, val background: Boolean = false)

/** What the player remembers between videos (the app's private preferences; nothing secret). */
class PlayerPrefs(private val prefs: KeyValueStore) {

    var subtitleStyle: SubtitleStyle
        get() = SubtitleStyle(
            size = SubtitleSize.entries.firstOrNull { it.name == prefs.getString(KEY_SIZE) } ?: SubtitleSize.M,
            background = prefs.getBoolean(KEY_BACKGROUND, false),
        )
        set(value) {
            prefs.putString(KEY_SIZE, value.size.name)
            prefs.putBoolean(KEY_BACKGROUND, value.background)
        }

    /**
     * The subtitle choice made last in the player's subtitle menu: null = never chosen,
     * "" = subtitles off, else the language code of the chosen track ("en", "pl", ...).
     */
    var subtitleLanguage: String?
        get() = prefs.getString(KEY_LANGUAGE)
        set(value) {
            prefs.putString(KEY_LANGUAGE, value)
        }

    /** How far above their usual place subtitles stand, in percent of the picture. */
    var subtitleHeight: Int
        get() = prefs.getString(KEY_HEIGHT)?.toIntOrNull() ?: 0
        set(value) {
            prefs.putString(KEY_HEIGHT, value.toString())
        }

    /** How much later than the picture the sound comes, in ms, for what it goes to: each [output] is late in its own way. */
    fun soundDelay(output: String): Int = prefs.getString(KEY_SOUND_DELAY + output)?.toIntOrNull() ?: 0

    fun keepSoundDelay(output: String, ms: Int) = prefs.putString(KEY_SOUND_DELAY + output, ms.toString())

    /** The picture fills the screen, and what does not fit is cut off. */
    var fillScreen: Boolean
        get() = prefs.getBoolean(KEY_FILL, false)
        set(value) {
            prefs.putBoolean(KEY_FILL, value)
        }

    /** Settings: when an episode ends, the next one starts by itself. */
    var autoplayNext: Boolean
        get() = prefs.getBoolean(KEY_AUTOPLAY, true)
        set(value) {
            prefs.putBoolean(KEY_AUTOPLAY, value)
        }

    /** Settings, on the iPhone and iPad only: films can go on in the small window over other apps. Off until it has been seen on a real one. */
    var smallWindow: Boolean
        get() = prefs.getBoolean(KEY_SMALL, false)
        set(value) {
            prefs.putBoolean(KEY_SMALL, value)
        }

    /** Settings, on televisions only: the screen goes to the rate of the film. Off until it has been measured on one. */
    var matchRate: Boolean
        get() = prefs.getBoolean(KEY_MATCH_RATE, false)
        set(value) {
            prefs.putBoolean(KEY_MATCH_RATE, value)
        }

    /** Settings, on televisions only: the sound is decoded in the app, never passed on to the television or amplifier as it is in the file. */
    var decodeSound: Boolean
        get() = prefs.getBoolean(KEY_DECODE_SOUND, false)
        set(value) {
            prefs.putBoolean(KEY_DECODE_SOUND, value)
        }

    /** How many pictures a second [title] (a film, a series, a channel) had the last time; null: not known. */
    fun rateOf(title: String): Float? = rates().firstOrNull { it.first == title }?.second

    fun keepRate(title: String, fps: Float) {
        if (title.isBlank() || '\n' in title) return
        val newest = rates().filter { it.first != title }.takeLast(RATES_KEPT - 1) + (title to fps)
        prefs.putString(KEY_RATES, newest.joinToString("\n") { "${it.second} ${it.first}" })
    }

    /** The newest last. */
    private fun rates(): List<Pair<String, Float>> = prefs.getString(KEY_RATES)?.lines().orEmpty().mapNotNull { line ->
        line.substringBefore(' ').toFloatOrNull()?.let { line.substringAfter(' ') to it }
    }

    private companion object {
        const val KEY_AUTOPLAY = "autoplay_next"
        const val KEY_SMALL = "small_window"
        const val KEY_MATCH_RATE = "match_rate"
        const val KEY_DECODE_SOUND = "decode_sound"
        const val KEY_RATES = "rates"
        const val RATES_KEPT = 200
        const val KEY_HEIGHT = "subtitle_height"
        const val KEY_SOUND_DELAY = "sound_delay_"
        const val KEY_FILL = "fill_screen"
        const val KEY_SIZE = "subtitle_size"
        const val KEY_BACKGROUND = "subtitle_background"
        const val KEY_LANGUAGE = "subtitle_language"
    }
}
