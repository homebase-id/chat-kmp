package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        assertEquals("#111111", faintness("#FFFFFF", null, lilac)?.fix?.ink)
        val midnight = listOf("#0D0628", "#240046", "#5A189A", "#9D4EDD")
        assertEquals("#FFFFFF", faintness("#111111", null, midnight)?.fix?.ink)
        val acrossTheRange = listOf("#FFFFFF", "#777777", "#000000")
        assertNull(faintness("#777777", null, acrossTheRange)?.fix, "no text reads on both ends, so there is no fix to offer")
        assertNull(faintness("#111111", null, lilac), "nothing is faint")
    }

    @Test
    fun aFaintAccentOnADarkBrownGradientGetsAFixThatMakesItRead() {
        val brown = listOf("#3B2418", "#5C3A24")
        val ink = CardOverrides.EMPTY.pickedColours(CardDesign.LINKS).ink!!
        val accent = CardOverrides.EMPTY.shownAccent(CardDesign.LINKS)!!
        assertFalse(readsOn(Color(hexToArgb(ink)), Color(hexToArgb(accent)), *brown.toTypedArray()))
        val fix = assertNotNull(faintness(ink, accent, brown)?.fix)
        val fixedInk = fix.ink ?: ink
        val fixedAccent = fix.accent ?: accent
        assertTrue(readsOn(Color(hexToArgb(fixedInk)), Color(hexToArgb(fixedAccent)), *brown.toTypedArray()), "$fix")
    }

    @Test
    fun aLightPairWithOnlyFaintTextFixesTheTextAlone() {
        val light = listOf("#F7F1E3", "#EADFC8")
        val fix = assertNotNull(faintness("#FFFFFF", "#1A3A8A", light)?.fix)
        assertEquals("#111111", fix.ink)
        assertNull(fix.accent)
        val dark = listOf("#1B1F24", "#2A2F36")
        val white = assertNotNull(faintness("#222222", "#F2D27A", dark)?.fix)
        assertEquals("#FFFFFF", white.ink)
        assertNull(white.accent)
    }

    @Test
    fun yourColoursAndTheGradientJudgeTheTextOnWhatItSitsOn() {
        val design = CardDesign.LINKS
        val gradient = CardOverrides.EMPTY.withBackdrop(CardBackgrounds.GRADIENT, CardBackdrop(from = "#1B1F24", to = "#2A2F36"))
        assertEquals(listOf("#1B1F24", "#2A2F36"), gradient.textGrounds(design))
        assertEquals(listOf(CardOverrides.EMPTY.pickedColours(design).ground!!), CardOverrides.EMPTY.textGrounds(design))
        assertEquals(emptyList(), CardOverrides.EMPTY.withBackdrop(CardBackgrounds.PHOTO, CardBackdrop(source = CardBackgrounds.PHOTO)).textGrounds(design))
        val fix = assertNotNull(gradient.faintness(design)?.fix)
        val colours = gradient.pickedColours(design)
        val fixed = gradient.withCustomColours(colours.copy(ink = fix.ink ?: colours.ink), design)
            .let { o -> fix.accent?.let { o.with(CardOption.ACCENT, it) } ?: o }
        assertNull(fixed.faintness(design), "after the gradient's fix, Your colours finds nothing faint")
        assertTrue(fixed.isReadable(design))
    }

    @Test
    fun aFaintButtonTextBecomesBlackOrWhite() {
        assertEquals("#000000", readableButtonText("#FFD166"))
        assertEquals("#FFFFFF", readableButtonText("#22345A"))
    }
}
