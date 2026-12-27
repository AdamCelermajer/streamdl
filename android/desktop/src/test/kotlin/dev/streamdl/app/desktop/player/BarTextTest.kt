package dev.streamdl.app.desktop.player

import kotlin.test.Test
import kotlin.test.assertEquals

class BarTextTest {
    @Test
    fun speeds() = assertEquals(listOf("0.5×", "1×", "1.25×", "2×"), listOf(0.5f, 1f, 1.25f, 2f).map(::speedText))

    @Test
    fun delays() = assertEquals(listOf("0.0 s", "0.1 s", "-0.3 s", "-1.5 s", "12.0 s"), listOf(0, 100, -300, -1500, 12_000).map(::delayText))
}
