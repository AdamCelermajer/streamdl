package dev.streamdl.app.desktop

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import dev.streamdl.app.ui.desk.DeskFonts
import dev.streamdl.app.ui.theme.Palette

/** The colours and the letters of the pages on a computer. */
internal object Look {
    /** Before anything is drawn. */
    fun setUp() {
        Palette.onComputers()
        DeskFonts.text = family("SofiaSans", 400, 500, 550, 600, 650, 700)
        DeskFonts.poster = family("SofiaSansExtraCondensed", 400, 500, 700, 750)
    }

    /** One file holds all weights; each is asked for by its number. */
    private fun family(name: String, vararg weights: Int): FontFamily {
        val bytes by lazy { checkNotNull(javaClass.getResourceAsStream("/fonts/$name.ttf")) { "$name did not come with the app" }.use { it.readBytes() } }
        return FontFamily(weights.map { Font("$name-$it", { bytes }, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })
    }
}
