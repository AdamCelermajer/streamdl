package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals

class OfferedSubtitlesTest {
    /** A player with two tracks of its own; a file it loads becomes the next one. */
    private class Vlc : OfferedSubtitles.Tracks {
        var tracks = listOf(3, 4)
        var shown = -1
        var open = true
        var language: String? = null
        val loaded = ArrayList<String>()

        fun arrives(id: Int, byItself: Boolean = true) {
            tracks = tracks + id
            if (byItself) shown = id
        }

        override fun ids() = tracks
        override fun current() = shown
        override fun select(id: Int) {
            shown = id
        }
        override fun load(file: SubtitleFile) {
            loaded += file.url
        }
        override fun shownLanguage() = language
        override fun isOpen() = open
    }

    private fun file(name: String, lang: String = "ron") = SubtitleFile("https://a.example/$name", local = false, lang, null, "Films")
    private val vlc = Vlc()
    private val files = OfferedSubtitles(vlc)

    @Test
    fun aFileIsLoadedWhenItIsChosenAndOnlyOnce() {
        files.add(file("1"), select = false)
        files.add(file("2"), select = false)
        files.look()
        assertEquals(emptyList(), vlc.loaded.toList())
        val (first, second) = files.files.map { it.first }
        files.select(second)
        assertEquals(second, files.current(), "shown as chosen while it is on its way")
        vlc.arrives(5)
        files.look()
        assertEquals(second, files.current())
        assertEquals(listOf(3, 4), files.inside(), "its track is not one of the video's")
        files.select(3)
        assertEquals(3, files.current())
        files.select(second)
        assertEquals(5, vlc.shown)
        files.select(first)
        vlc.arrives(6, byItself = false)
        files.look()
        assertEquals(6, vlc.shown)
        assertEquals(listOf("https://a.example/2", "https://a.example/1"), vlc.loaded.toList())
    }

    @Test
    fun theWantedLanguageWaitsForTheVideo() {
        vlc.open = false
        files.add(file("1"), select = true)
        files.look()
        assertEquals(emptyList(), vlc.loaded.toList())
        vlc.open = true
        files.look()
        assertEquals(1, vlc.loaded.size)
    }

    @Test
    fun theVideosOwnSubtitlesInThatLanguageStay() {
        vlc.shown = 3
        vlc.language = "ro"
        files.add(file("1"), select = true)
        files.look()
        assertEquals(emptyList(), vlc.loaded.toList())
        assertEquals(3, files.current())
    }

    @Test
    fun aFileThatDoesNotComeIsGivenUp() {
        files.add(file("1"), select = false)
        vlc.shown = 4
        files.select(files.files.single().first)
        repeat(60) { files.look() }
        assertEquals(4, files.current())
        assertEquals(listOf(3, 4), files.inside())
    }

    @Test
    fun anotherOneInTheWantedLanguageTakesItsPlace() {
        vlc.shown = 4
        files.add(file("1"), select = true)
        files.add(file("2", "eng"), select = false)
        files.add(file("3", "ro"), select = false)
        repeat(200) { files.look() }
        assertEquals(listOf("1", "3"), vlc.loaded.map { it.substringAfterLast('/') })
        assertEquals(-1, files.current(), "nobody asked for what the video shows by itself")
        // An addon answers later.
        for (name in listOf("4", "5")) files.add(file(name), select = false)
        files.look()
        vlc.arrives(5)
        files.look()
        assertEquals(files.files[3].first, files.current())
        files.add(file("6"), select = false)
        repeat(200) { files.look() }
        assertEquals(listOf("1", "3", "4"), vlc.loaded.map { it.substringAfterLast('/') })
    }

    @Test
    fun offIsOffAlsoWhenTheWantedOneDidNotCome() {
        files.add(file("1"), select = true)
        repeat(100) { files.look() }
        files.select(-1)
        files.add(file("2"), select = false)
        repeat(100) { files.look() }
        assertEquals(1, vlc.loaded.size)
        assertEquals(-1, files.current())
    }

    @Test
    fun offWhileAFileIsOnItsWay() {
        files.add(file("1"), select = false)
        files.select(files.files.single().first)
        files.select(-1)
        assertEquals(-1, files.current())
    }
}
