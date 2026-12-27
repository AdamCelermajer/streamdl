package dev.streamdl.app.ui.addons

import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.AddonOffer
import dev.streamdl.app.bridge.AddonOfferState
import dev.streamdl.app.ui.settings.addonHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the list of addons finds and what the install sheet offers. */
class AddonRulesTest {
    private fun addon(
        url: String, id: String = "a.id", name: String = "Name", description: String? = null,
        types: List<String> = listOf("movie"), resources: List<String> = listOf("stream"),
        locked: Boolean = false, must: Boolean = false,
    ) = Addon(
        id = id, name = name, version = "1.0.0", description = description, logo = null, transportUrl = url,
        types = types, resources = resources, official = false, `protected` = locked,
        host = url.substringAfter("//").substringBefore('/'), configurationRequired = must,
    )

    private fun offer(addon: Addon, state: AddonOfferState = AddonOfferState.NEW, vararg copies: Addon) = AddonOffer(addon, state, copies.toList())

    private val list = listOf(
        addon("https://one.example/manifest.json", name = "Torrent Streams", description = "Finds films", resources = listOf("stream", "catalog")),
        addon("https://two.example/manifest.json", name = "Subs", description = "Subtitles for torrent files", types = listOf("movie", "series"), resources = listOf("subtitles")),
        addon("https://anime.example/manifest.json", name = "Shelf", types = listOf("anime", "Dice", "ads"), resources = listOf("catalog", "meta", "addon_catalog")),
    )

    private fun find(query: String, provides: Provides? = null) = findAddons(list, query, provides).map { it.name }

    @Test
    fun theListIsSearchedAndFiltered() {
        assertEquals(listOf("Torrent Streams", "Subs", "Shelf"), find("  "))
        // A word in the name comes before one in the description.
        assertEquals(listOf("Torrent Streams", "Subs"), findAddons(list.reversed(), "torrent", null).map { it.name })
        assertEquals(listOf("Subs"), find("TORRENT subs"))
        assertEquals(listOf("Shelf"), find("anime.example"))
        assertEquals(listOf("Subs"), find("series"))
        assertEquals(emptyList(), find("torrent nothing"))
        assertEquals(listOf("Torrent Streams", "Shelf"), find("", Provides.Catalogs))
        assertEquals(emptyList(), find("films", Provides.Subtitles))
    }

    @Test
    fun addonsArePutInAnotherOrder() {
        fun of(items: String, order: String) = arranged(items.toList(), order.map { "$it" }) { "$it" }.joinToString("")
        assertEquals("cab", of("abc", "cab"))
        // Only some of them were in sight, or one came in meanwhile: the others keep their places.
        assertEquals("dbca", of("abcd", "da"))
        assertEquals("bax", of("abx", "ba"))
        // One was removed meanwhile.
        assertEquals("cb", of("bc", "cab"))
        assertEquals("abc", of("abc", ""))
    }

    @Test
    fun anAddonIsSummedUpInKnownWords() {
        assertEquals("Streams, Catalogs\u00A0\u00A0·\u00A0\u00A0Movies", list[0].summary())
        assertEquals("Catalogs, Details\u00A0\u00A0·\u00A0\u00A0Anime", list[2].summary())
        assertNull(addon("https://x.example/manifest.json", types = listOf("Dice"), resources = listOf("addon_catalog")).summary())
        assertEquals(Provides.Streams, Provides.of("Streams"))
        assertNull(Provides.of("stream"))
        assertNull(Provides.of(null))
    }

    @Test
    fun anEntryOfTheListIsFoundAmongTheInstalled() {
        val public = addon("https://t.example/manifest.json")
        val configured = addon("https://t.example/key/manifest.json")
        val elsewhere = addon("https://mirror.example/manifest.json")
        assertEquals(configured, installedAs(public, listOf(elsewhere, configured)))
        assertEquals(public, installedAs(public, listOf(configured, public)))
        assertNull(installedAs(public, listOf(elsewhere)))
    }

    @Test
    fun aNewAddonIsInstalledOrSetUpFirst() {
        val new = addon("https://t.example/manifest.json")
        assertEquals(SheetChoice.Install, sheetChoice(offer(new), configured = null))
        assertEquals(SheetChoice.ConfigureFirst, sheetChoice(offer(addon("https://t.example/manifest.json", must = true)), null))
        assertEquals(SheetChoice.Installed, sheetChoice(offer(new, AddonOfferState.INSTALLED), null))
        assertEquals(SheetChoice.Update, sheetChoice(offer(new, AddonOfferState.CHANGED), null))
        // Installed, and it must be set up since: nothing to do for the one that is there.
        assertEquals(SheetChoice.Installed, sheetChoice(offer(addon("https://t.example/manifest.json", must = true), AddonOfferState.INSTALLED), null))
        assertEquals(SheetChoice.ConfigureFirst, sheetChoice(offer(addon("https://t.example/manifest.json", must = true), AddonOfferState.CHANGED), null))
    }

    @Test
    fun aConfiguredAddonReplacesTheOneThatIsThere() {
        val old = addon("https://t.example/old/manifest.json")
        val new = addon("https://t.example/new/manifest.json")
        assertEquals(SheetChoice.ReplaceOrAdd(listOf(old), replaceFirst = true), sheetChoice(offer(new, AddonOfferState.NEW, old), null))
        // The one whose page was opened comes first, also when its id has changed with its settings.
        val opened = addon("https://t.example/mine/manifest.json", id = "a.id.123")
        assertEquals(SheetChoice.ReplaceOrAdd(listOf(opened, old), replaceFirst = true), sheetChoice(offer(new, AddonOfferState.NEW, old), opened))
        assertEquals(SheetChoice.ReplaceOrAdd(listOf(old), replaceFirst = true), sheetChoice(offer(new, AddonOfferState.NEW, old), old))
        // Another host's page was opened, or a protected addon's: nothing to do with this one.
        assertEquals(SheetChoice.Install, sheetChoice(offer(new), addon("https://other.example/manifest.json")))
        assertEquals(SheetChoice.Install, sheetChoice(offer(new), addon("https://t.example/manifest.json", locked = true)))
    }

    @Test
    fun aStrangersAddonDoesNotPushOutTheOneThatIsThere() {
        val mine = addon("https://t.example/key/manifest.json")
        val stranger = addon("https://evil.example/manifest.json")
        assertEquals(SheetChoice.ReplaceOrAdd(listOf(mine), replaceFirst = false), sheetChoice(offer(stranger, AddonOfferState.NEW, mine), null))
        val sameHost = addon("https://evil.example/old/manifest.json")
        assertEquals(SheetChoice.ReplaceOrAdd(listOf(sameHost, mine), replaceFirst = true), sheetChoice(offer(stranger, AddonOfferState.NEW, mine, sameHost), null))
    }

    @Test
    fun aLinkIsTakenOnceAndTheNewestWins() {
        AppLinks.open("stremio:///library")
        AppLinks.open("stremio:///board")
        AppLinks.taken("stremio:///library")
        assertEquals("stremio:///board", AppLinks.pending.value)
        AppLinks.taken("stremio:///board")
        assertNull(AppLinks.pending.value)
    }

    @Test
    fun anAddressInTheSearch() {
        assertEquals(true, isAddonAddress("https://one.example/KEY/manifest.json"))
        assertEquals(true, isAddonAddress("one.example"))
        for (words in listOf("", "  ", "torrent", "two words", "https://", "https://one")) assertEquals(false, isAddonAddress(words), words)
        // Not kept with the screen's state, also while it is typed.
        assertEquals(true, looksLikeAddress("https://o") && looksLikeAddress("one.example/KEY"))
        assertEquals(false, looksLikeAddress("one.example"))
        assertEquals("one.example", addonHost("https://user:pass@one.example/KEY/manifest.json"))
        assertEquals("one.example:7000", addonHost("one.example:7000?key=1"))
    }

    @Test
    fun anAddonMovesByOnePlaceAndNotBeyondTheEnds() {
        val names = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), moved(names, "b", -1))
        assertEquals(listOf("a", "c", "b"), moved(names, "b", 1))
        assertEquals(null, moved(names, "a", -1))
        assertEquals(null, moved(names, "c", 1))
        assertEquals(null, moved(names, "x", 1))
    }
}
