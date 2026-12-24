package dev.streamdl.app.ui.detail

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import kotlin.test.Test
import kotlin.test.assertEquals

class TitleLinksTest {
    @Test
    fun namesWithAnAddressCanBeTapped() {
        val opened = ArrayList<String>()
        val text = namesText("Cast: ", listOf("Ada", "Sam"), ", ", mapOf("Sam" to "stremio:///search?search=Sam", "Old" to "x"), Color.White) { opened += it }
        assertEquals("Cast: Ada, Sam", text.text)
        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals("Sam", text.text.substring(link.start, link.end))
        (link.item as LinkAnnotation.Clickable).let { it.linkInteractionListener!!.onClick(it) }
        assertEquals(listOf("stremio:///search?search=Sam"), opened)
    }

    @Test
    fun whatIsSent() {
        assertEquals("Sintel (2010)\nhttps://www.imdb.com/title/tt1727587/", shareText("Sintel", 2010, "https://www.imdb.com/title/tt1727587/"))
        assertEquals("Sintel\nhttps://a.example/s", shareText("Sintel", null, "https://a.example/s"))
    }
}
