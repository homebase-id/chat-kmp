package id.homebase.core.ui.screens.card

import kotlin.test.Test
import kotlin.test.assertTrue

class CardSuggestedColoursTest {

    private val dark = CardPalette(ground = "#14213D", ink = "#F0F4FA", accent = "#7FD4E8", surface = "#22345A", surfaceInk = "#F0F4FA")
    private val light = CardPalette(ground = "#F3EADB", ink = "#2B2118", accent = "#B5523B", surface = "#FFFFFF", surfaceInk = "#2B2118")

    @Test
    fun everySuggestionReadsOnWhatItMeets() {
        for (colours in listOf(dark, light)) {
            val accents = suggestedColours(ColourTarget.ACCENT, colours)
            val grounds = suggestedColours(ColourTarget.GROUND, colours)
            val inks = suggestedColours(ColourTarget.INK, colours)
            assertTrue(accents.size > 3 && grounds.size > 3 && inks.size > 3, "$colours")
            assertTrue(accents.all { contrastRatio(it, colours.ground!!) >= ACCENT_CONTRAST }, "$accents")
            assertTrue(grounds.all { contrastRatio(colours.ink!!, it) >= READABLE_CONTRAST && contrastRatio(colours.accent!!, it) >= ACCENT_CONTRAST }, "$grounds")
            assertTrue(inks.all { contrastRatio(it, colours.ground!!) >= READABLE_CONTRAST }, "$inks")
            assertTrue(suggestedColours(ColourTarget.SURFACE_INK, colours).all { contrastRatio(it, colours.surface!!) >= READABLE_CONTRAST })
        }
    }
}
