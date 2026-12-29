@file:OptIn(ExperimentalComposeUiApi::class)

package dev.streamdl.app.desktop.player.linux

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.sun.jna.Memory
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.player.Mpv
import dev.streamdl.app.desktop.player.VideoSurface
import java.awt.Color
import java.awt.Component
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/**
 * An experiment (`-Dstreamdl.wayland=true`): on Wayland only a window of Wayland's own can show HDR, and nobody can put a window
 * of the app exactly over it. So mpv has its window for itself, over the whole screen, and draws the controls into its picture:
 * they are drawn here, out of sight, and only the stripes of them that changed are handed to it. White in them is the white of
 * ordinary programs, however bright the film is. Mouse and keys come from mpv.
 */
internal class WaylandSurface : VideoSurface {
    override val component: Component = JPanel().apply { background = Color.BLACK }
    override val drawsControls get() = true

    override val mpvOptions = mapOf(
        "gpu-context" to "waylandvk", "fullscreen" to "yes", "title" to "StreamDL", "wayland-app-id" to "streamdl",
        // What the film is goes to the screen as it is, where that can show it.
        "target-colorspace-hint" to "auto",
        "input-cursor" to "yes", "cursor-autohide" to "2500", "input-default-bindings" to "no", "input-vo-keyboard" to "yes",
    )

    override fun whenReady(ready: (Long) -> Unit) = SwingUtilities.invokeLater { ready(-1) }

    private lateinit var mpv: Mpv
    private lateinit var press: (Int) -> Unit
    private lateinit var touched: () -> Unit
    private var content: @Composable () -> Unit = {}
    private var scene: ImageComposeScene? = null
    private var width = 0
    private var height = 0
    private var shown = false
    private var mouse = Offset.Zero

    /** What mpv shows: it reads a stripe from here once, when it is told of it. */
    private var pixels: Memory? = null
    private var before = LongArray(0)
    private var there = BooleanArray(0)

    // For measuring.
    private var frames = 0
    private var stripes = 0
    private var spent = 0L

    /** As often as the controls can change while they are seen. */
    private val clock = Timer(33) { draw() }

    override fun drawControls(mpv: Mpv, content: @Composable () -> Unit, touched: () -> Unit, press: (Int) -> Unit) {
        this.mpv = mpv
        this.content = content
        this.touched = touched
        this.press = press
        mpv.takeInput(KEYS.keys + BUTTONS) { what, words -> SwingUtilities.invokeLater { input(what, words) } }
    }

    override fun controlsShown(shown: Boolean) {
        this.shown = shown
        if (shown) return clock.start()
        clock.stop()
        for (stripe in there.indices) if (there[stripe]) mpv.removeOverlay(stripe)
        there.fill(false)
        before.fill(0)
        if (Times.on && frames > 0) System.err.println("CONTROLS ${width}x$height frames=$frames stripes=$stripes each=${spent / frames / 1000} us")
        frames = 0
        stripes = 0
        spent = 0
    }

    private fun input(what: String, words: List<String>) {
        val scene = scene
        when (what) {
            "size" -> resized(words[0].toInt(), words[1].toInt())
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
                if (name.startsWith("MBTN")) {
                    touched()
                    scene?.sendPointerEvent(if (down) PointerEventType.Press else PointerEventType.Release, mouse, button = PointerButton.Primary)
                } else if (name.startsWith("WHEEL")) {
                    if (down) scene?.sendPointerEvent(PointerEventType.Scroll, mouse, Offset(0f, if (name == "WHEEL_UP") -1f else 1f))
                } else if (down || state.startsWith("r")) KEYS[name]?.let(press)
            }
        }
    }

    private fun resized(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width == this.width && height == this.height) return
        this.width = width
        this.height = height
        scene?.close()
        // (A 4K screen: everything twice as large.)
        scene = ImageComposeScene(width, height, Density(if (height >= 1800) 2f else 1f), kotlinx.coroutines.Dispatchers.Main) { content() }
        pixels = Memory(width * 4L * height)
        val count = (height + STRIPE - 1) / STRIPE
        before = LongArray(count)
        there = BooleanArray(count)
    }

    private fun draw() {
        val scene = scene ?: return
        val pixels = pixels ?: return
        if (!shown || !scene.hasInvalidations() && frames > 0) return
        val begun = System.nanoTime()
        val image = scene.render(begun)
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val row = width * 4
        val map = image.peekPixels()
        val from = map?.addr ?: return
        val source = com.sun.jna.Pointer(from)
        val rows = map.rowBytes.toLong()
        val line = LongArray(width / 2)
        for (stripe in there.indices) {
            val top = stripe * STRIPE
            val lines = minOf(STRIPE, height - top)
            // A sum over the stripe: only what changed is handed over.
            var sum = 1L
            var any = 0L
            for (y in top until top + lines) {
                source.read(y * rows, line, 0, line.size)
                for (two in line) {
                    any = any or (two and FAINT)
                    sum = sum * 1_000_003 + two
                }
                pixels.write(y.toLong() * row, line, 0, line.size)
            }
            if (any == 0L) {
                if (there[stripe]) mpv.removeOverlay(stripe)
                there[stripe] = false
            } else if (sum != before[stripe] || !there[stripe]) {
                mpv.overlay(stripe, 0, top, pixels.share(top.toLong() * row), width, lines, row)
                there[stripe] = true
                stripes++
            }
            before[stripe] = sum
        }
        image.close()
        check(info.width == width)
        frames++
        spent += System.nanoTime() - begun
    }

    override fun close() {
        clock.stop()
        scene?.close()
        scene = null
    }

    companion object {
        val wanted get() = System.getProperty("streamdl.wayland") == "true" && System.getenv("WAYLAND_DISPLAY") != null

        private const val STRIPE = 120

        /** Two points of the picture with an opacity of more than 3 in 255. (All of the controls are not quite transparent, for Windows.) */
        private const val FAINT = 0x7C00_0000_FC00_0000L or (0x80L shl 56)

        private val BUTTONS = setOf("MBTN_LEFT", "WHEEL_UP", "WHEEL_DOWN")
        private val KEYS = mapOf(
            "SPACE" to KeyEvent.VK_SPACE, "ESC" to KeyEvent.VK_ESCAPE, "LEFT" to KeyEvent.VK_LEFT, "RIGHT" to KeyEvent.VK_RIGHT, "UP" to KeyEvent.VK_UP, "DOWN" to KeyEvent.VK_DOWN,
            "f" to KeyEvent.VK_F, "m" to KeyEvent.VK_M, "n" to KeyEvent.VK_N, "c" to KeyEvent.VK_C, "a" to KeyEvent.VK_A, "s" to KeyEvent.VK_S, "k" to KeyEvent.VK_K, "j" to KeyEvent.VK_J, "l" to KeyEvent.VK_L,
        )
    }
}
