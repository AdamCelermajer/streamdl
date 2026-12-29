@file:OptIn(InternalComposeUiApi::class)

package dev.streamdl.app.desktop.player.linux

import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.sun.jna.Memory
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.CrashLog
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.player.DrawnControls
import dev.streamdl.app.desktop.player.Mpv
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.awt.event.KeyEvent
import java.util.stream.IntStream
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Where an HDR film plays while its screen is in HDR mode: only a window of Wayland's own can show that, the app's are of X11,
 * and nobody can put one of those exactly over it. So mpv has its window for itself, over the whole screen, and shows the
 * controls in its picture: they are drawn here, out of sight, and only the parts that changed are handed to it. White in them
 * is the white of ordinary programs, however bright the film is. Mouse and keys come from mpv. Window's thread only.
 */
internal class HdrWindow(private val mpv: Mpv, private val touched: () -> Unit, private val press: (Int) -> Unit, private val close: () -> Unit, private val broken: () -> Unit) : DrawnControls {
    /** mpv has moved there. */
    var isOpen = false
        private set

    /** The controls, as they are drawn. */
    var content: @Composable () -> Unit = {}
    private var listens = false
    private var recomposer: FrameRecomposer? = null
    private var scene: ComposeScene? = null
    private var size = IntSize.Zero
    private var bands = emptyList<Band>()
    private var isNew = true
    private var shown = false
    private var mouse = Offset.Zero

    // For measuring.
    private var frames = 0
    private var handed = 0
    private var spent = 0L

    /** As often as the controls can change while they are seen. */
    private val clock: Timer = Timer(33) { careful(::draw) }

    /** An error here must not end the film. */
    private fun careful(work: () -> Unit) {
        runCatching(work).onFailure {
            CrashLog.write("hdr", it)
            clock.stop()
            broken()
        }
    }

    /** To the [screen], as Wayland calls it. */
    fun open(screen: String) {
        if (isOpen) return
        isOpen = true
        if (!listens) mpv.takeInput(KEYS.keys + BUTTONS + CLOSED) { what, words -> SwingUtilities.invokeLater { if (isOpen) careful { input(what, words) } } }
        listens = true
        mpv.moveInto(-1, THERE + ("fs-screen-name" to screen))
    }

    /** Back into the window [handle] of the app, with its [options]. */
    fun leave(handle: Long, options: Map<String, String>) {
        if (!isOpen) return
        controlsShown(false)
        isOpen = false
        mpv.moveInto(handle, BACK + options)
    }

    override fun controlsShown(shown: Boolean) {
        this.shown = shown
        if (shown) return clock.start()
        clock.stop()
        bands.forEach { it.remove(mpv) }
        isNew = true
        if (Times.on && frames > 0) System.err.println("CONTROLS $size frames=$frames parts=$handed each=${spent / frames / 1000} us")
        frames = 0
        handed = 0
        spent = 0
    }

    private fun input(what: String, words: List<String>) {
        when (what) {
            "size" -> resized(IntSize(words[0].toInt(), words[1].toInt()))
            "mouse" -> {
                val now = Offset(words[0].toFloat(), words[1].toFloat())
                if (now == mouse) return
                mouse = now
                touched()
                scene?.sendPointerEvent(PointerEventType.Move, now)
            }
            "key" -> {
                val (name, state) = words
                val down = state.startsWith("d") || state.startsWith("p")
                if (name == CLOSED) {
                    close()
                } else if (name.startsWith("MBTN")) {
                    touched()
                    scene?.sendPointerEvent(if (down) PointerEventType.Press else PointerEventType.Release, mouse, button = PointerButton.Primary)
                } else if (name.startsWith("WHEEL")) {
                    if (down) scene?.sendPointerEvent(PointerEventType.Scroll, mouse, Offset(0f, if (name == "WHEEL_UP") -1f else 1f))
                } else if (down || state.startsWith("r")) KEYS[name]?.let(press)
            }
        }
    }

    private fun resized(now: IntSize) {
        if (now.width <= 0 || now.height <= 0 || now == size) return
        forget()
        size = now
        val recomposer = FrameRecomposer(Dispatchers.Main) {}
        val around = object : PlatformContext by PlatformContext.Empty() {
            override val windowInfo = object : WindowInfo {
                override val isWindowFocused = true
                override val containerSize = now
            }
        }
        // (A 4K screen: everything twice as large.)
        val density = Density(if (now.height >= 1800) 2f else 1f)
        scene = CanvasLayersComposeScene(recomposer, density, size = now, platformContext = around, invalidateLayout = {}, invalidateDraw = {}).also { it.setContent(content = content) }
        this.recomposer = recomposer
        bands = (0 until (now.height + BAND - 1) / BAND).map { Band(it, now) }
    }

    /** What the controls draw now, not yet as points. Null: the same as before. */
    private fun record(): Picture? {
        val scene = scene ?: return null
        val recomposer = recomposer ?: return null
        if (!isNew && !recomposer.hasPendingWork() && !scene.hasPendingMeasureOrLayout && !scene.hasPendingDraw) return null
        isNew = false
        recomposer.performFrame(System.nanoTime())
        scene.measureAndLayout()
        return PictureRecorder().use {
            scene.draw(it.beginRecording(Rect.makeWH(size.width.toFloat(), size.height.toFloat())).asComposeCanvas())
            it.finishRecordingAsPicture()
        }
    }

    private fun draw() {
        // (mpv still reads what it was given last.)
        if (!shown || bands.any { it.isRead }) return
        val begun = System.nanoTime()
        val picture = record() ?: return
        picture.use {
            val outline = Outline(it, size)
            IntStream.range(0, bands.size).parallel().forEach { i -> bands[i].draw(it, outline) }
        }
        for (band in bands) if (band.handOver(mpv)) handed++
        frames++
        spent += System.nanoTime() - begun
    }

    fun close() {
        isOpen = false
        clock.stop()
        forget()
    }

    private fun forget() {
        scene?.close()
        recomposer?.close()
        scene = null
        recomposer = null
        bands = emptyList()
        isNew = true
    }

    /** The whole of it very small: where there is anything at all. */
    private class Outline(picture: Picture, size: IntSize) {
        private val width = (size.width + SMALL - 1) / SMALL
        private val height = (size.height + SMALL - 1) / SMALL
        private val points: ByteArray = Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.scale(1f / SMALL, 1f / SMALL)
            surface.canvas.drawPicture(picture)
            surface.makeImageSnapshot().use { image -> org.jetbrains.skia.Bitmap.makeFromImage(image).use { it.readPixels()!! } }
        }

        /** From where to where across there is something between these lines, in points of the screen. Null: nothing. */
        fun across(top: Int, bottom: Int): IntRange? {
            var first = Int.MAX_VALUE
            var last = -1
            for (y in (top / SMALL - 1).coerceAtLeast(0)..(bottom / SMALL).coerceAtMost(height - 1)) for (x in 0 until width) {
                // (All of the controls are not quite transparent, for Windows.)
                if (points[(y * width + x) * 4 + 3].toInt() and 0xFF <= FAINT) continue
                if (x < first) first = x
                if (x > last) last = x
            }
            return if (last < 0) null else (first - 1).coerceAtLeast(0) * SMALL..(last + 2) * SMALL
        }
    }

    /** Some lines of the screen, which mpv shows as a picture of their own. Drawn beside the one it has, and handed over when they differ. */
    private class Band(private val id: Int, private val screen: IntSize) {
        private class Side(val pixels: Memory, var place: IntRange?)

        private val top = id * BAND
        private val lines = minOf(BAND, screen.height - top)
        private var there: Side? = null
        private var next: Side? = null

        @Volatile
        var isRead = false

        fun draw(picture: Picture, outline: Outline) {
            val place = outline.across(top, top + lines)?.let { it.first..minOf(it.last, screen.width) }
            val side = next ?: Side(Memory(screen.width * 4L * lines), null).also { next = it }
            side.place = place ?: return
            val width = place.last - place.first
            Surface.makeRasterDirect(ImageInfo(width, lines, ColorType.BGRA_8888, ColorAlphaType.PREMUL), Pointer.nativeValue(side.pixels), width * 4).use {
                it.canvas.clear(Color.TRANSPARENT)
                it.canvas.translate(-place.first.toFloat(), -top.toFloat())
                it.canvas.drawPicture(picture)
            }
        }

        /** True: mpv gets something new. */
        fun handOver(mpv: Mpv): Boolean {
            val new = next ?: return false
            val place = new.place
            val old = there
            if (place == null) {
                if (old == null) return false
                remove(mpv)
                return true
            }
            val width = place.last - place.first
            val bytes = width * 4L * lines
            if (old != null && old.place == place && old.pixels.getByteBuffer(0, bytes) == new.pixels.getByteBuffer(0, bytes)) return false
            isRead = true
            mpv.overlay(id, place.first, top, new.pixels, width, lines, width * 4) { isRead = false }
            there = new
            next = old ?: Side(Memory(screen.width * 4L * BAND), null)
            return true
        }

        fun remove(mpv: Mpv) {
            if (there != null) mpv.removeOverlay(id)
            // (The memory stays: mpv may still read it.)
            next = next ?: there
            there = null
        }
    }

    companion object {
        /** Where Java's screens begin, and the one a window is on. */
        fun screens(): List<Pair<Int, Int>> = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds.run { x to y } }
        fun screenOf(window: Window): Pair<Int, Int> = window.graphicsConfiguration.bounds.run { x to y }

        val isPossible get() = !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()

        /** What mpv draws with there. */
        const val CONTEXT = "waylandvk"
        private const val BAND = 128
        private const val SMALL = 16
        private const val FAINT = 4

        private val THERE = mapOf(
            "vo" to "gpu-next", "gpu-context" to CONTEXT, "fullscreen" to "yes", "title" to "StreamDL", "wayland-app-id" to "streamdl",
            // What the film is goes to the screen as it is.
            "target-colorspace-hint" to "auto",
            // (The way that waits for the screen by itself can stand still in Mesa 25 and 26 when the desktop skips a picture.)
            "vulkan-swap-mode" to "mailbox",
            "input-cursor" to "yes", "cursor-autohide" to "2500", "input-default-bindings" to "no", "input-vo-keyboard" to "yes",
        )
        private val BACK = mapOf("fullscreen" to "no", "vulkan-swap-mode" to "auto", "input-cursor" to "no", "cursor-autohide" to "no", "input-vo-keyboard" to "no")

        private const val CLOSED = "CLOSE_WIN"
        private val BUTTONS = setOf("MBTN_LEFT", "WHEEL_UP", "WHEEL_DOWN")
        private val KEYS = mapOf(
            "SPACE" to KeyEvent.VK_SPACE, "ESC" to KeyEvent.VK_ESCAPE, "LEFT" to KeyEvent.VK_LEFT, "RIGHT" to KeyEvent.VK_RIGHT, "UP" to KeyEvent.VK_UP, "DOWN" to KeyEvent.VK_DOWN,
            "f" to KeyEvent.VK_F, "F11" to KeyEvent.VK_F11, "m" to KeyEvent.VK_M, "n" to KeyEvent.VK_N, "c" to KeyEvent.VK_C, "a" to KeyEvent.VK_A, "s" to KeyEvent.VK_S,
            "k" to KeyEvent.VK_K, "j" to KeyEvent.VK_J, "l" to KeyEvent.VK_L,
        )
    }
}
