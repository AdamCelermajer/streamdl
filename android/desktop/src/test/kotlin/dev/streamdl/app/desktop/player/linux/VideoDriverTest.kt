package dev.streamdl.app.desktop.player.linux

import dev.streamdl.app.desktop.player.linux.VideoDriver.Answer
import dev.streamdl.app.desktop.player.linux.VideoDriver.Choice
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoDriverTest {
    private fun of(vararg cards: Choice) = Choice.of(cards.toList())
    private val all = VideoDriver.WANTED
    private val patented = setOf(7, 17, 18)
    private val av1 = 32

    @Test
    fun theSystemsOwnDriverComesFirst() {
        var loaded = false
        assertEquals(Answer.SYSTEM, of(Choice(all + 12) { loaded = true; all }))
        assertFalse(loaded)
        // An older card: neither can do more.
        assertEquals(Answer.SYSTEM, of(Choice(patented) { patented }))
        assertEquals(Answer.SYSTEM, of(Choice(patented) { null }))
    }

    @Test
    fun thePartFillsWhatTheSystemLeavesOut() {
        assertEquals(Answer.PART, of(Choice(all - patented) { all }))
        assertEquals(Answer.PART, of(Choice(all - av1) { all }))
        assertEquals(Answer.PART, of(Choice(emptySet()) { patented }))
    }

    @Test
    fun butNotWhereSomethingWouldBeLost() {
        assertEquals(Answer.SYSTEM, of(Choice(all - av1) { all - 7 }))
        // Two cards: one answer for both.
        assertEquals(Answer.SYSTEM, of(Choice(all - patented) { all }, Choice(setOf(7)) { null }))
        assertEquals(Answer.PART, of(Choice(all - patented) { all }, Choice(emptySet()) { null }))
        assertEquals(Answer.PART, of(Choice(all - patented) { all }, Choice(patented) { patented }))
    }

    @Test
    fun withoutACardThatDecodesThereIsNone() {
        assertEquals(Answer.NONE, of())
        assertEquals(Answer.NONE, of(Choice(emptySet()) { null }))
        // (JPEG only.)
        assertEquals(Answer.NONE, of(Choice(setOf(12)) { setOf(12) }))
    }

    @Test
    fun onlyThePartThatCameWithTheAppIsLoaded() {
        val folder = Files.createTempDirectory("part").toFile()
        try {
            val file = File(folder, "a_drv_video.so").apply { writeText("abc") }
            val sums = File(folder, "SHA256SUMS")
            assertFalse(VideoDriver.partIsWhole(folder, file.name))
            sums.writeText("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  a_drv_video.so\n")
            assertTrue(VideoDriver.partIsWhole(folder, file.name))
            assertFalse(VideoDriver.partIsWhole(folder, "b_drv_video.so"))
            assertFalse(VideoDriver.partIsWhole(folder, null))
            assertFalse(VideoDriver.partIsWhole(null, file.name))
            file.writeText("ab")
            assertFalse(VideoDriver.partIsWhole(folder, file.name))
        } finally {
            folder.deleteRecursively()
        }
    }
}
