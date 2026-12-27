package dev.streamdl.app.player

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonAnswerTest {
    private fun stream(id: String) = StreamItem(
        id = id, name = null, description = null, source = StreamSource.Url("https://v.example/$id"), filename = null, sizeBytes = null, headers = emptyMap(),
        bingeGroup = null, addonUrl = ONE, addonName = "A", kind = "series", metaId = "m", videoId = "v", playable = true, downloadable = true, subtitles = emptyList(),
    )

    private fun loaded(addon: String, vararg ids: String, error: String? = null, request: Long = 7) =
        CoreEvent.StreamsLoaded(request, StreamGroup("A", addon, ids.map(::stream), error))

    private fun started(vararg addons: String) = CoreEvent.StreamsStarted(7, addons.map { "A" }, addons.toList())

    @Test
    fun bothGroupsOfAnAddonCount() {
        val answer = AddonAnswer(7, ONE)
        assertFalse(answer.isWhole(started(ONE, TWO, ONE)))
        assertFalse(answer.isWhole(loaded(ONE, "own")))
        assertFalse(answer.isWhole(loaded(TWO, "other")))
        assertFalse(answer.isWhole(loaded(ONE, "old", request = 6)))
        assertTrue(answer.isWhole(loaded(ONE, "asked")))
        assertEquals(listOf("own", "asked"), answer.streams().map { it.id })
        assertFalse(answer.finished)
    }

    @Test
    fun anAddonWithOneGroupIsNotWaitedForLonger() {
        val answer = AddonAnswer(7, ONE)
        assertFalse(answer.isWhole(started(ONE, TWO)))
        assertTrue(answer.isWhole(loaded(ONE, "asked")))
    }

    @Test
    fun anErrorCountsOnlyWhenThereIsNothingElse() {
        val some = AddonAnswer(7, ONE)
        some.isWhole(started(ONE, ONE))
        some.isWhole(loaded(ONE, "own"))
        assertTrue(some.isWhole(loaded(ONE, error = "no answer")))
        assertEquals(listOf("own"), some.streams().map { it.id })
        val none = AddonAnswer(7, ONE)
        none.isWhole(started(ONE))
        none.isWhole(loaded(ONE, error = "no answer"))
        assertFailsWith<CoreException.Network> { none.streams() }
        // Nothing at all in time, or the addon is not installed any more.
        assertFailsWith<CoreException.Network> { AddonAnswer(7, ONE).streams() }
        val removed = AddonAnswer(7, ONE)
        assertTrue(removed.isWhole(CoreEvent.StreamsFinished(7)))
        assertTrue(removed.streams().isEmpty())
    }

    private companion object {
        const val ONE = "https://one.example/manifest.json"
        const val TWO = "https://two.example/manifest.json"
    }
}
