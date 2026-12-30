package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubtitleGroupsTest {
    private var last = 0
    private fun track(lang: String, addon: String? = null, label: String? = null, kind: SubtitleKind? = subtitleKind(label)) =
        PlayerTrack(++last, lang, null, SubtitleTrackInfo(languageCode(lang), languageName(lang), label, addon, kind))

    @Test
    fun theOwnLanguagesComeFirstThenTheOthersByName() {
        val groups = subtitleGroups(listOf(track("spa"), track("zht"), track("und"), track("pob"), track("eng"), track("zhs"), track("ara"), track("spa")), own = listOf("en", "pt", "", "en"))
        assertEquals(
            listOf("English", "Portuguese, Brazil", "Arabic", "Chinese, simplified", "Chinese, traditional", "Spanish", "Unknown language"), groups.map { it.language },
        )
        assertEquals(listOf(true, true, false), groups.take(3).map { it.own })
        assertEquals(2, groups.single { it.language == "Spanish" }.versions.size)
    }

    @Test
    fun byTheirOwnNames() {
        val groups = subtitleGroups(listOf(track("und"), track("hun"), track("cze"), track("dan"), track("bul"), track("bul"), track("eng"), track("rum")), own = listOf("ro", "en")).byNativeName()
        assertEquals(listOf("Română", "English", "Čeština", "Dansk", "Magyar", "Български", "Unknown language"), groups.map { it.native })
    }

    @Test
    fun aNumberStandsApartFromTheName() {
        assertEquals(listOf("Films v3 (1)", "Films v3 (2)"), subtitleGroups(listOf(track("eng", "Films v3"), track("eng", "Films v3")), own = emptyList()).single().versions.map { it.name })
    }

    @Test
    fun aVersionSaysWhereItIsFromAndWhatItIsFor() {
        val tracks = listOf(
            track("eng", "Films"), track("eng", "Archive", "Forced"), track("eng"), track("eng", "Films"), track("eng", label = "English SDH"), track("eng", label = "Commentary"), track("eng", label = "English"),
        )
        assertEquals(
            listOf(
                "From the video 1" to null, "From the video" to "For the hard of hearing", "From the video" to "Commentary", "From the video 2" to null,
                "Films 1" to null, "Archive" to "Only foreign speech", "Films 2" to null,
            ),
            subtitleGroups(tracks, emptyList()).single().versions.map { it.name to it.detail },
        )
    }

    @Test
    fun aLanguageAloneMeansAllThatIsSaid() {
        val forced = track("eng", label = "Forced")
        val hearing = track("eng", label = "SDH")
        val whole = track("eng", "Films")
        assertEquals(whole.info?.addon, subtitleGroups(listOf(forced, hearing, whole), emptyList()).single().usual.name)
        assertEquals(hearing.id, subtitleGroups(listOf(forced, hearing), emptyList()).single().usual.id)
    }

    @Test
    fun whatTheNameOfATrackSays() {
        assertEquals(SubtitleKind.Hearing, subtitleKind("English [CC]"))
        assertEquals(SubtitleKind.Foreign, subtitleKind("Forced (Foreign parts)"))
        assertNull(subtitleKind("Commentary"))
        assertNull(subtitleKind("Accent"))
    }
}
