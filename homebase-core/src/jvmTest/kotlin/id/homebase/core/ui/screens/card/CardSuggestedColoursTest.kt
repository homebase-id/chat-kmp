package id.homebase.core.ui.screens.card

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardSuggestedColoursTest {

    private val frost = CardPalette(ground = "#F1F3F6", ink = "#1B2230", accent = "#1A66D6", surface = "#FFFFFF", surfaceInk = "#1B2230")

    private val dark = CardPalette(ground = "#14213D", ink = "#F0F4FA", accent = "#7FD4E8", surface = "#22345A", surfaceInk = "#F0F4FA")
    private val light = CardPalette(ground = "#F3EADB", ink = "#2B2118", accent = "#B5523B", surface = "#FFFFFF", surfaceInk = "#2B2118")

    @Test
    fun everySuggestionReadsOnWhatItMeets() {
        for (colours in listOf(dark, light, frost)) {
            val accents = suggestedColours(ColourTarget.ACCENT, colours)
            val grounds = suggestedColours(ColourTarget.GROUND, colours)
            val inks = suggestedColours(ColourTarget.INK, colours)
            assertTrue(accents.size > 3 && grounds.size > 3 && inks.isNotEmpty(), "$colours ${accents.size} ${grounds.size}")
            assertTrue(accents.all { contrastRatio(it, colours.ground!!) >= ACCENT_CONTRAST }, "$accents")
            assertTrue(grounds.all { contrastRatio(colours.ink!!, it) >= READABLE_CONTRAST && contrastRatio(colours.accent!!, it) >= ACCENT_CONTRAST }, "$grounds")
            assertTrue(inks.all { contrastRatio(it, colours.ground!!) >= READABLE_CONTRAST }, "$inks")
            assertTrue(accents.withIndex().none { (i, a) -> accents.drop(i + 1).any { looksLike(it, a) } }, "$accents")
            assertTrue(suggestedColours(ColourTarget.SURFACE_INK, colours).all { contrastRatio(it, colours.surface!!) >= READABLE_CONTRAST })
            assertTrue(suggestedColours(ColourTarget.GRADIENT, colours).all { contrastRatio(colours.ink!!, it) >= READABLE_CONTRAST })
        }
    }

    @Test
    fun oneColourMakesAGradientWhoseEndStillReads() {
        val light = gradientEndFor("#F5E6C8", ink = "#1B1F24", accent = "#1F45A8")
        assertTrue(contrastRatio("#1B1F24", light) >= READABLE_CONTRAST && contrastRatio(light, "#F5E6C8") > 1.1)
        val dark = gradientEndFor("#1C425C", ink = "#FFFFFF", accent = null)
        assertTrue(contrastRatio("#FFFFFF", dark) >= READABLE_CONTRAST && contrastRatio(dark, "#1C425C") > 1.1)
    }

    @Test
    fun aFaintGradientsFixIsTheTextThatReadsOnEveryStop() {
        val lilac = MESH_GRADIENTS.first().stops
        assertEquals("#111111", readableInkOn(lilac, accent = null))
        val midnight = listOf("#0D0628", "#240046", "#5A189A", "#9D4EDD")
        assertEquals("#FFFFFF", readableInkOn(midnight, accent = null))
        val acrossTheRange = listOf("#FFFFFF", "#777777", "#000000")
        assertNull(readableInkOn(acrossTheRange, accent = null), "no text reads on both ends, so there is no fix to offer")
        assertNull(readableInkOn(lilac, accent = "#FFFFFF"), "an accent that can't read there isn't fixed by the text")
    }

    @Test
    fun aFaintTextColourOnAPlainGroundKeepsItsHue() {
        val fixed = assertNotNull(readableShade("#8899AA", "#F3EADB"))
        assertTrue(contrastRatio(fixed, "#F3EADB") >= READABLE_CONTRAST)
        fun hue(hex: String) = java.awt.Color.decode(hex).let { java.awt.Color.RGBtoHSB(it.red, it.green, it.blue, null)[0] * 360f }
        assertEquals(hue("#8899AA"), hue(fixed), 2f)
        assertEquals("#2B2118", readableShade("#2B2118", "#F3EADB"), "a readable colour stays as it is")
    }

    @Test
    fun aFaintButtonTextBecomesBlackOrWhite() {
        assertEquals("#000000", readableButtonText("#FFD166"))
        assertEquals("#FFFFFF", readableButtonText("#22345A"))
    }
}
