package dev.streamdl.app.player

import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.activity.ComponentActivity
import dev.streamdl.app.platform.Platform

/** The screen of a television as [ScreenRate] needs it. Its numbers for the modes can be other ones each time it changes. */
internal interface RateScreen {
    val now: ScreenMode?
    val modes: List<ScreenMode>
    val clockMs: Long

    /** The mode with this number is wanted for as long as the player's window is seen; 0: the usual one. */
    fun ask(id: Int)

    /** Who hears of each change, on the main thread; null: nobody any more. */
    fun follow(changed: (() -> Unit)?)
    fun later(ms: Long, what: Runnable)
    fun never(what: Runnable)
    fun log(text: String)
}

/**
 * Puts the screen of a television into the rate of the film (the setting [PlayerPrefs.matchRate]), so that each picture stands for
 * the same time ([screenFor]). The screen is dark for a moment then: nothing of the film may play in the dark ([holds]).
 * What a title had the last time is asked for before the film is opened, and is right most of the time. One for each player's
 * activity, on the main thread but for [found] and [picture]. [changed]: [holds] is another now.
 */
internal class ScreenRate(private val screen: RateScreen?, private val prefs: PlayerPrefs, private val changed: () -> Unit) {
    constructor(activity: ComponentActivity, prefs: PlayerPrefs, changed: () -> Unit) : this(WindowScreen.of(activity), prefs, changed)

    /** The screen is changing: nothing may start. For [LONGEST_MS] at most, whatever the screen does. */
    @Volatile
    var holds = false
        private set
    private var said = false

    @Volatile
    private var on = false
    private var key: String? = null

    /** Pictures a second of what plays, 0: not known. [known]: by the film itself, not from the last time. */
    @Volatile
    private var rate = 0f

    @Volatile
    private var known = false

    @Volatile
    private var pictures = RateFinder()

    private var seen = true

    /** The mode that was asked for, whether the screen has it ([there]), and since when it is waited for (null: it is not). */
    private var wanted: ScreenMode? = null
    private var since: Long? = null
    private var there = false

    private val heard = Runnable {
        if (known) key?.let { prefs.keepRate(it, rate) }
        look()
    }
    private val settled = Runnable { over("the screen was there after ${waitedMs() - SETTLE_MS} ms") }
    private val late = Runnable { over(if (there) "the screen did not settle in $LONGEST_MS ms" else "the screen was not there after $LONGEST_MS ms") }

    /** [key]'s video is opened next: what a title is known by, or null. [isFilm]: it is not a channel. */
    fun begins(key: String?, isFilm: Boolean) {
        val screen = screen ?: return
        val on = prefs.matchRate
        if (on && !this.on) screen.follow(::screenChanged)
        if (!on && this.on) screen.follow(null)
        this.on = on
        this.key = key
        known = false
        pictures = RateFinder()
        rate = if (on) key?.let(prefs::rateOf) ?: 0f else 0f
        if (on) screen.log("the ${if (isFilm) "film" else "channel"} had ${if (rate > 0) "$rate pictures a second" else "no known rate"} the last time")
        look()
    }

    /** The film has [fps] pictures a second. From any thread. */
    fun found(fps: Float) {
        val screen = screen ?: return
        val its = knownRate(fps.toDouble()) ?: return
        if (!on) return
        known = true
        if (its != rate) {
            rate = its
            // At once: the player could begin before the main thread has time to look.
            holds = true
        }
        screen.later(0, heard)
    }

    /** A picture is shown that has this time in the film, one after the other, from one thread. For what does not say its rate. */
    fun picture(timeUs: Long) {
        if (on && !known) pictures.add(timeUs)?.let(::found)
    }

    /** False: nobody sees the film (stopped, picture in picture, an error in its place), and the screen is as it always is. */
    fun shows(visible: Boolean) {
        if (visible == seen) return
        seen = visible
        look()
    }

    fun close() {
        on = false
        screen?.follow(null)
        look()
    }

    /** What the screen is to do now. */
    private fun look() {
        val now = screen?.now
        if (!on || !seen || rate == 0f || now == null) return go(null)
        // What it has already is asked for as well: it can be from the player before this one, whose window is about to close.
        val mode = screenFor(rate, now, screen.modes) ?: now.takeIf { it.suits(rate) }
        if (mode == null) screen.log("the screen has nothing for $rate pictures a second")
        go(mode)
    }

    private fun go(mode: ScreenMode?) {
        val screen = screen ?: return
        if (mode == null || wanted?.isLike(mode) != true) {
            stopWaiting()
            wanted = mode
            there = mode != null && screen.now?.isLike(mode) == true
            screen.ask(mode?.id ?: 0)
            if (mode != null && !there) waitFor(mode)
        }
        say()
    }

    private fun waitFor(mode: ScreenMode) {
        val screen = screen ?: return
        screen.log("the screen goes from ${screen.now?.hz} to ${mode.hz} for $rate pictures a second")
        since = screen.clockMs
        screen.later(LONGEST_MS, late)
    }

    /** The screen has changed, or something about it. */
    private fun screenChanged() {
        val screen = screen ?: return
        val wanted = wanted ?: return
        val same = screen.modes.firstOrNull { it.isLike(wanted) }
        if (same == null) {
            // Another television, or another size.
            this.wanted = null
            return look()
        }
        screen.ask(same.id)
        val has = screen.now?.isLike(wanted) == true
        if (has == there) return
        there = has
        when {
            has -> if (since != null) screen.later(SETTLE_MS, settled)
            since != null -> screen.never(settled)
            // It had it, and lost it: the player before this one has closed, or the cable was out.
            else -> waitFor(wanted)
        }
        say()
    }

    private fun waitedMs() = (screen?.clockMs ?: 0) - (since ?: 0)

    private fun over(text: String) {
        screen?.log(text)
        stopWaiting()
        say()
    }

    private fun stopWaiting() {
        screen?.never(settled)
        screen?.never(late)
        since = null
    }

    private fun say() {
        // ([found] can have said it before: who has seen that waits, and must hear that it was for nothing.)
        val told = said || holds
        holds = since != null
        if (said == holds && told == holds) return
        said = holds
        changed()
    }

    private companion object {
        /** From when the system has the new mode until the television shows it. */
        const val SETTLE_MS = 1_000L
        const val LONGEST_MS = 3_500L
    }
}

/** The screen that the window of [activity] is on: the only one a television has. */
private class WindowScreen(private val activity: ComponentActivity, private val displays: DisplayManager) : RateScreen, DisplayManager.DisplayListener {
    private val main = Handler(Looper.getMainLooper())
    private val display get() = displays.getDisplay(Display.DEFAULT_DISPLAY)
    private var changed: (() -> Unit)? = null

    override val now get() = display?.mode?.let(::modeOf)
    override val modes get() = display?.supportedModes.orEmpty().map(::modeOf)
    override val clockMs get() = SystemClock.elapsedRealtime()

    private fun modeOf(mode: Display.Mode) = ScreenMode(
        mode.modeId, mode.physicalWidth, mode.physicalHeight, mode.refreshRate,
        // (Before Android 14 all of them are said to show the same.)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) mode.supportedHdrTypes.toSet() else emptySet(),
    )

    override fun ask(id: Int) {
        val window = activity.window
        if (window.attributes.preferredDisplayModeId != id) window.attributes = window.attributes.apply { preferredDisplayModeId = id }
    }

    override fun follow(changed: (() -> Unit)?) {
        displays.unregisterDisplayListener(this)
        this.changed = changed
        if (changed != null) displays.registerDisplayListener(this, main)
    }

    override fun later(ms: Long, what: Runnable) {
        main.postDelayed(what, ms)
    }

    override fun never(what: Runnable) = main.removeCallbacks(what)

    override fun log(text: String) {
        Log.i("StreamDL", "player: $text")
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) changed?.invoke()
    }

    override fun onDisplayAdded(displayId: Int) = onDisplayChanged(displayId)
    override fun onDisplayRemoved(displayId: Int) = Unit

    companion object {
        /** null: not a television, or its owner has told Android that no film may change the screen. */
        fun of(activity: ComponentActivity): WindowScreen? {
            if (!Platform.current.isTv) return null
            val displays = activity.getSystemService(DisplayManager::class.java) ?: return null
            val never = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && displays.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER
            return if (never) null else WindowScreen(activity, displays)
        }
    }
}
