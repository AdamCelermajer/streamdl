package dev.streamdl.app.desktop

import dev.streamdl.app.platform.KeyValueStore
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/** Size and place of the window, kept between starts. The numbers are those of AWT, which are also Compose's dp here. */
internal data class WindowPlace(val bounds: Rectangle?, val maximized: Boolean) {
    fun save(settings: KeyValueStore) {
        settings.putString(BOUNDS, bounds?.run { "$x $y $width $height" })
        settings.putBoolean(MAXIMIZED, maximized)
    }

    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 800
        const val MIN_WIDTH = 420
        const val MIN_HEIGHT = 560
        private const val BOUNDS = "bounds"
        private const val MAXIMIZED = "maximized"

        fun read(settings: KeyValueStore, screens: List<Rectangle> = screens()): WindowPlace {
            val saved = settings.getString(BOUNDS)?.split(' ')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 4 }?.let { (x, y, w, h) -> Rectangle(x, y, w, h) }
            return WindowPlace(fit(saved, screens), settings.getBoolean(MAXIMIZED, false))
        }

        /** [saved] as it can be used on the [screens] there are now. Null: in the middle, at the usual size. */
        fun fit(saved: Rectangle?, screens: List<Rectangle>): Rectangle? {
            if (saved == null || saved.width < MIN_WIDTH || saved.height < MIN_HEIGHT) return null
            // Its title bar has to be somewhere the mouse can take it.
            val bar = Rectangle(saved.x, saved.y, saved.width, 30)
            val screen = screens.maxByOrNull { it.intersection(bar).run { if (isEmpty) 0 else width * height } } ?: return null
            val seen = screen.intersection(bar)
            if (seen.isEmpty || seen.width < 120 || seen.height < 20) return null
            return Rectangle(saved.x, saved.y, minOf(saved.width, screen.width), minOf(saved.height, screen.height))
        }

        /** The usual size, or what a small screen has room for beside its task bar. */
        fun usualSize(room: Rectangle? = room()): Dimension =
            Dimension(minOf(WIDTH, room?.width ?: WIDTH).coerceAtLeast(MIN_WIDTH), minOf(HEIGHT, room?.height ?: HEIGHT).coerceAtLeast(MIN_HEIGHT))

        private fun room(): Rectangle? = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()

        private fun screens(): List<Rectangle> =
            runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds } }.getOrDefault(emptyList())
    }
}
