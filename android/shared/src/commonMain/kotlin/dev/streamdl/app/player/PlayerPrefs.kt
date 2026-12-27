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

    private companion object {
        const val KEY_AUTOPLAY = "autoplay_next"
        const val KEY_HEIGHT = "subtitle_height"
        const val KEY_FILL = "fill_screen"
        const val KEY_SIZE = "subtitle_size"
        const val KEY_BACKGROUND = "subtitle_background"
        const val KEY_LANGUAGE = "subtitle_language"
    }
}
