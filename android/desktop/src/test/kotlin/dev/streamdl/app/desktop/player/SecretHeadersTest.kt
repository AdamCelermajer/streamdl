package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.player.SmallServer.Reply
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SecretHeadersTest {
    private val secret = listOf("User-Agent" to "Me", "X-Token" to "t")
    private val harmless = listOf("User-Agent" to "Me")
    private val video = SmallServer.wav(1)

    private fun master(vararg lists: String) =
        Reply(("#EXTM3U\n" + lists.joinToString("") { "#EXT-X-STREAM-INF:BANDWIDTH=1\n$it\n" }).toByteArray(), "application/vnd.apple.mpegurl")

    private fun list(vararg pieces: String) =
        Reply(("#EXTM3U\n#EXT-X-TARGETDURATION:1\n" + pieces.joinToString("") { "#EXTINF:1,\n$it\n" } + "#EXT-X-ENDLIST\n").toByteArray(), "application/vnd.apple.mpegurl")

    /** The headers mpv gets for [path] of a server that answers so. */
    private fun given(path: String, answers: Map<String, Reply>): List<Pair<String, String>> = SmallServer { at, _ -> answers[at] ?: Reply(video) }.use { server ->
        runBlocking { SecretHeaders.check(server.url + path, secret) }.headers
    }

    @Test
    fun a_value_with_other_letters() = SmallServer { _, _ -> Reply(video) }.use { server ->
        val headers = listOf("X-Token" to "t\u00e9\u4e2d")
        val link = runBlocking { SecretHeaders.check("${server.url}/a", headers) }
        assertEquals(headers, link.headers)
        assertEquals(listOf("/a"), server.told.toList())
    }

    @Test
    fun whatever_goes_wrong_there_is_something_to_open() = runBlocking {
        val closed = SmallServer { _, _ -> Reply() }.apply { close() }.url
        for (link in listOf("$closed/a", "http://", "nothing")) assertEquals(harmless, SecretHeaders.check(link, secret).headers, link)
        // (A name no header can have.)
        assertEquals(harmless, SecretHeaders.check("$closed/a", harmless + ("a\nb" to "c")).headers)
    }

    @Test
    fun a_redirect_to_another_server() = SmallServer { _, _ -> Reply(video) }.use { other ->
        SmallServer { _, _ -> Reply(to = "${other.url}/b") }.use { server ->
            val link = runBlocking { SecretHeaders.check("${server.url}/a", secret) }
            assertEquals("${other.url}/b", link.url)
            assertEquals(harmless, link.headers)
            assertEquals(1, server.told.size)
            assertTrue(other.told.isEmpty())
        }
    }

    @Test
    fun a_playlist_that_stays_on_its_server() {
        val answers = mapOf("/m" to master("one", "two"), "/one" to list("1.ts", "2.ts"), "/two" to list("3.ts"))
        assertEquals(secret, given("/m", answers))
        // Also one that does not say what it is.
        assertEquals(secret, given("/m", answers.mapValues { Reply(it.value.body) }))
        assertEquals(secret, given("/one", answers))
    }

    @Test
    fun one_list_of_many_that_leads_away() {
        val good = mapOf("/m" to master("one", "two"), "/one" to list("1.ts", "2.ts"))
        assertEquals(harmless, given("/m", good + ("/two" to list("http://b.example/3.ts"))))
        assertEquals(harmless, given("/m", good + ("/two" to Reply(to = "http://b.example/two"))))
        assertEquals(harmless, given("/m", mapOf("/m" to Reply(master("one", "http://b.example/two").body))))
    }

    @Test
    fun pieces_that_are_sent_on() =
        assertEquals(harmless, given("/one", mapOf("/one" to list("1.ts", "2.ts"), "/2.ts" to Reply(to = "http://b.example/2.ts"))))

    @Test
    fun a_text_that_is_no_playlist() = assertEquals(harmless, given("/a", mapOf("/a" to Reply("[playlist]\nFile1=http://b.example/a\n".toByteArray()))))
}
