package dev.streamdl.app.ui.tv

import dev.streamdl.app.bridge.DiscoverCatalog
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.ui.discover.ChosenList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChannelListsTest {
    private fun list(name: String, addon: String = "IPTV", id: String = "live-$name", genres: List<String> = listOf("All", "News")) = DiscoverCatalog("http://$addon/manifest.json", addon, id, "tv", name, genres, true)

    @Test
    fun aListIsCalledByItsNameAndTheAddonOnlyWhereThereAreSeveral() {
        val lists = listOf(list("All channels"), list("France"), list("", id = "x"))
        assertEquals(listOf("All channels", "France", "IPTV"), lists.map(listNames(lists)))
        val more = lists + list("France", "Other TV") + list("live-y", "Other TV", id = "live-y")
        assertEquals(listOf("All channels, IPTV", "France, IPTV", "IPTV", "France, Other TV", "Other TV"), more.map(listNames(more)))
    }

    @Test
    fun theListOfLastTimeIsRemembered() {
        val values = hashMapOf<String, String?>("list" to "http://IPTV/secret/manifest.json|live-France|tv")
        val chosen = ChosenList(object : KeyValueStore {
            override fun getString(key: String) = values[key]
            override fun putString(key: String, value: String?) { values[key] = value }
            override fun getBoolean(key: String, default: Boolean) = default
            override fun putBoolean(key: String, value: Boolean) = Unit
        })
        val lists = listOf(list("France"), list("Israel"))
        assertNull(chosen.of(lists))
        assertNull(values["list"], "what 0.8.0 kept is gone")
        chosen.save(lists[1], "News")
        assertEquals(lists[1] to "News", chosen.of(lists))
        assertTrue(values.values.none { it != null && "manifest" in it }, "no address is kept")
        // Two addons of one name.
        val twin = lists[1].copy(addonUrl = "http://other/manifest.json")
        assertEquals(lists[1], chosen.of(listOf(twin, lists[1]))?.first)
        // The group is gone, then the list.
        val now = list("Israel", genres = listOf("All"))
        assertEquals(now to null, chosen.of(listOf(lists[0], now)))
        assertNull(chosen.of(listOf(lists[0])))
    }
}
