package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamSectionsTest {
    private fun url(host: String) = "https://$host.example/secret/manifest.json"

    private fun group(name: String, host: String, vararg ids: String, error: String? = null) = StreamGroup(
        name, url(host),
        ids.map {
            StreamItem(
                id = it, name = it, description = null, source = StreamSource.Url("https://files.example/$it"), filename = null, sizeBytes = null,
                headers = emptyMap(), bingeGroup = null, addonUrl = url(host), addonName = name, kind = "movie", metaId = "tt1", videoId = "tt1",
                playable = true, downloadable = true,
            )
        },
        error,
    )

    private fun ids(section: StreamSection) = section.streams.map { it.id }

    @Test
    fun twoAddonsWithOneNameKeepTheirOwnStreams() {
        var sections = startSections(listOf("Examplio", "Planet | SampleHost", "Examplio"), listOf(url("a"), url("c"), url("b")))
        assertEquals(listOf("Examplio", "Planet | SampleHost", "Examplio 2"), sections.map { it.addonName })
        assertTrue(sections.none { "secret" in it.key })
        assertEquals(3, sections.distinctBy { it.key }.size)
        // The second one answers first.
        sections = sections.answered(group("Examplio", "b", "b1", "b2"))
        assertTrue(sections[0].pending && !sections[2].pending)
        sections = sections.answered(group("Examplio", "a", "a1"))
        assertEquals(listOf("a1"), ids(sections[0]))
        assertEquals(listOf("b1", "b2"), ids(sections[2]))
        assertEquals(listOf("All", "Examplio", "Planet", "Examplio 2"), addonChoices(sections, loading = true).map { it.label })
    }

    @Test
    fun anAddonThatAnswersTwiceIsOneSection() {
        var sections = startSections(listOf("Free Films", "Free Films", "Other"), listOf(url("f"), url("f"), url("o")))
        assertEquals(listOf("Free Films", "Other"), sections.map { it.addonName })
        sections = sections.answered(group("Free Films", "f", "own-0"))
        assertTrue(sections[0].pending)
        assertEquals(listOf("own-0"), ids(sections[0]))
        // What is there counts more than a second question that failed.
        val failed = sections.answered(group("Free Films", "f", error = "no answer"))
        assertEquals(listOf("own-0"), ids(failed[0]))
        assertNull(failed[0].error)
        assertFalse(failed[0].pending)
        assertEquals(listOf("own-0", "a0-0"), ids(sections.answered(group("Free Films", "f", "a0-0"))[0]))
    }

    @Test
    fun buttonsStayInPlaceUntilAllHaveAnswered() {
        var sections = startSections(listOf("Examplio", "Empty", "Planet | SampleHost", "Broken"), listOf(url("t"), url("e"), url("c"), url("b")))
        sections = sections.answered(group("Empty", "e")).answered(group("Examplio", "t", "1", "2", "3"))
        val during = addonChoices(sections, loading = true)
        assertEquals(listOf("All", "Examplio", "Empty", "Planet", "Broken"), during.map { it.label })
        assertEquals(listOf<Int?>(3, 3, 0, null, null), during.map { it.count })
        assertEquals(listOf(true, true, false, true, true), during.map { it.enabled })
        assertEquals(listOf(false, false, false, true, true), during.map { it.pending })

        sections = sections.answered(group("Planet | SampleHost", "c", "4")).answered(group("Broken", "b", error = "no answer")).finished()
        val after = addonChoices(sections, loading = false)
        assertEquals(listOf("All", "Examplio", "Planet", "Broken"), after.map { it.label })
        assertEquals(listOf<Int?>(4, 3, 1, null), after.map { it.count })
        assertEquals(listOf(false, false, false, true), after.map { it.failed })
        assertNull(commonFailure(sections))
    }

    @Test
    fun whatOnlyABrowserOpensComesLast() {
        fun pages(name: String, host: String, vararg ids: String) = group(name, host, *ids).let { g -> g.copy(streams = g.streams.map { it.copy(source = StreamSource.External("https://shop.example")) }) }
        val asked = startSections(listOf("Shops", "Films", "Both", "Slow"), listOf(url("s"), url("f"), url("b"), url("w")))
        // Nothing moves before it has answered.
        assertEquals(listOf("Shops", "Films", "Both", "Slow"), asked.pagesLast().map { it.addonName })
        val mixed = pages("Both", "b", "4").let { it.copy(streams = it.streams + group("Both", "b", "5").streams) }
        val sections = asked.answered(pages("Shops", "s", "1", "2")).answered(group("Films", "f", "3")).answered(mixed)
        assertEquals(listOf("Films", "Both", "Slow", "Shops"), sections.pagesLast().map { it.addonName })
        assertEquals(listOf("3", "5"), sections.pagesLast().flatMap { it.streams }.filter { it.playsHere }.map { it.id })
    }

    @Test
    fun whyThereIsNothing() {
        val asked = startSections(listOf("A", "B"), listOf(url("a"), url("b")))
        assertNull(commonFailure(emptyList()))
        assertNull(commonFailure(asked.answered(group("A", "a", error = "no connection")).answered(group("B", "b"))))
        assertEquals("no connection", commonFailure(asked.answered(group("A", "a", error = "no connection")).answered(group("B", "b", error = "no connection"))))
        assertEquals("your addons did not answer", commonFailure(asked.answered(group("A", "a", error = "no connection")).answered(group("B", "b", error = "refused"))))
    }

    @Test
    fun noButtonsWithNothingToChoose() {
        assertEquals(emptyList(), addonChoices(emptyList(), loading = true))
        val one = startSections(listOf("Examplio"), listOf(url("t")))
        assertEquals(emptyList(), addonChoices(one, loading = true))
        val two = startSections(listOf("Examplio", "Empty"), listOf(url("t"), url("e"))).answered(group("Examplio", "t", "1"))
        assertEquals(3, addonChoices(two, loading = true).size)
        assertEquals(emptyList(), addonChoices(two.finished(), loading = false))
        assertEquals(emptyList(), addonChoices(startSections(listOf("A", "B"), listOf(url("a"), url("b"))).finished(), loading = false))
    }

    @Test
    fun theWholeNameWhenTheShortOnesAreTheSame() {
        val sections = startSections(listOf("Planet | SampleHost", "Planet | Mine", "| odd"), listOf(url("e"), url("m"), url("o")))
        assertEquals(listOf("All", "Planet | SampleHost", "Planet | Mine", "| odd"), addonChoices(sections, loading = true).map { it.label })
    }

    @Test
    fun aStreamDoesNotRepeatItsAddonsName() {
        assertEquals("4K HDR", withoutAddon("Planet 4K HDR", "Planet"))
        assertEquals("1080p", withoutAddon("Planet  ·  1080p", "Planet | SampleHost"))
        assertEquals("1080p", withoutAddon("planet | samplehost - 1080p", "Planet | SampleHost"))
        assertEquals("", withoutAddon("Planet", "Planet"))
        // Another name, or not in front.
        assertEquals("Planets 4K", withoutAddon("Planets 4K", "Planet"))
        assertEquals("Planet+ 4K", withoutAddon("Planet+ 4K", "Planet"))
        assertEquals("[+] Planet 4K", withoutAddon("[+] Planet 4K", "Planet"))
        assertEquals("4K", withoutAddon("4K", ""))
    }
}
