package id.homebase.core.ui.screens.card

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardColoursTest {

    private val own = CardPalette(ground = "#1B2E26", ink = "#F5E9D0", surface = "#F5E9D0", surfaceInk = "#1B2E26")

    @Test
    fun hexSurvivesTheTripThroughHsv() {
        val steps = (0..255 step 17)
        for (r in steps) for (g in steps) for (b in steps) {
            val hex = argbToHex((r shl 16) or (g shl 8) or b)
            assertEquals(hex, Hsv.of(hex).toHex())
        }
        assertEquals(Hsv(120f, 1f, 1f), Hsv.of("#00FF00"))
        assertEquals(Hsv(0f, 0f, 0f), Hsv.of("#000000"))
    }

    @Test
    fun contrastIsTheWcagRatio() {
        assertEquals(21.0, contrastRatio("#000000", "#FFFFFF"), 0.01)
        assertEquals(1.0, contrastRatio("#1A66D6", "#1a66d6"), 0.001)
        assertEquals(4.48, contrastRatio("#777777", "#FFFFFF"), 0.01)
    }

    @Test
    fun mutedFadesTheInkOnlyAsFarAsItStillReads() {
        val muted = mutedFor("#FFFFFF", "#1E5B45")
        assertNotEquals("#FFFFFF", muted)
        assertTrue(contrastRatio(muted, "#1E5B45") >= READABLE_CONTRAST)
        assertEquals("#777777", mutedFor("#777777", "#FFFFFF"))
    }

    @Test
    fun theNearestReadableShadeReadsAndKeepsItsHue() {
        for ((text, under) in listOf("#777777" to "#FFFFFF", "#3366CC" to "#1B1F24", "#F2B84B" to "#F7E7A6", "#808080" to "#808080")) {
            val shade = assertNotNull(nearestShade(text) { contrastRatio(it, under) >= READABLE_CONTRAST }, "$text on $under")
            assertTrue(contrastRatio(shade, under) >= READABLE_CONTRAST, "$text on $under -> $shade")
        }
        assertEquals("#000000", nearestShade("#000000") { true })
    }

    @Test
    fun posterTakesEveryOneOfItsSchemesAndNoLightGround() {
        for (scheme in CardDesignSpecs.of(CardDesign.POSTER)!!.schemes) assertTrue(posterTakes(scheme.ground), scheme.id)
        assertTrue(posterTakes(argbToHex(CardDesign.baseArgb(CardDesign.POSTER))))
        assertFalse(posterTakes("#F1F3F6"))
        assertFalse(posterTakes("#1E88E5"))
    }

    @Test
    fun ownColoursSurviveSavingAndADesignSwitch() {
        val picked = CardOverrides().with(CardOption.ACCENT, "#F2B84B").withCustomColours(own, CardDesign.BOARD).prunedFor(CardDesign.BOARD)
        val palette = picked.palette!!
        assertEquals(own.copy(muted = mutedFor(own.ink!!, own.ground!!), accent = "#F2B84B"), palette)
        val webMuted = picked.copy(palette = palette.copy(muted = "#8899AA"))
        assertEquals("#8899AA", webMuted.with(CardOption.DISPLAY_FONT, "caveat").prunedFor(CardDesign.BOARD).palette?.muted)
        assertEquals(picked, CardOverrides.fromJson(picked.toJson()).prunedFor(CardDesign.BOARD))
        assertEquals(palette, picked.switchedTo(CardDesign.LINKS).palette)
        assertEquals(palette.copy(accent = null), picked.switchedTo(CardDesign.POSTER).palette)
    }

    @Test
    fun ownColoursOnASchemesGroundStayTheOwnersAndShowAsCustom() {
        val forest = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first()
        val mine = CardOverrides().withStyle(cardStylesFor(CardDesign.BOARD)[1], CardDesign.BOARD)
            .withCustomColours(forest.applyTo(null).copy(ink = "#FFE9A8", muted = null), CardDesign.BOARD).prunedFor(CardDesign.BOARD)
        assertEquals("#FFE9A8", mine.palette?.ink)
        val styles = cardStylesFor(CardDesign.BOARD)
        assertTrue(styles.none { it.matches(mine) })
        assertEquals(CUSTOM_STYLE_ID, customStyle(styles, mine, CardDesign.BOARD)?.id)
    }

    @Test
    fun pickingASchemesOwnColoursIsThatScheme() {
        val forest = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first()
        val picked = CardOverrides().withCustomColours(forest.applyTo(null).copy(muted = null), CardDesign.BOARD).prunedFor(CardDesign.BOARD)
        assertEquals(forest.applyTo(null), picked.palette)
        assertEquals(forest.ground, cardStylesFor(CardDesign.BOARD).single { it.matches(picked) }.ground)
    }

    @Test
    fun posterDarkensALightGroundAndDropsOneItIsSwitchedTo() {
        val light = own.copy(ground = "#E8F0FF", ink = "#10273F")
        val poster = CardOverrides().withCustomColours(light, CardDesign.POSTER).prunedFor(CardDesign.POSTER)
        val ground = poster.palette!!.ground!!
        assertTrue(posterTakes(ground), ground)
        assertEquals("#10273F", poster.palette.ink)

        val links = CardOverrides().withCustomColours(light, CardDesign.LINKS).prunedFor(CardDesign.LINKS)
        assertEquals("#E8F0FF", links.palette?.ground)
        assertNull(links.switchedTo(CardDesign.POSTER).palette)
    }

    @Test
    fun aPresetCardStartsThePickerFromThePresetsColours() {
        for (design in CardDesign.all) {
            val picked = CardOverrides().pickedColours(design)
            assertEquals(CardDesign.presetColours(design), picked, design)
            assertTrue(cardStylesFor(design).first().matches(CardOverrides().withCustomColours(picked, design).prunedFor(design)), design)
        }
    }

    @Test
    fun pickingThePresetsOwnColoursIsThePreset() {
        for (design in CardDesign.all) {
            val accent = CardOverrides().with(CardOption.ACCENT, "#F2B84B")
            assertEquals(accent.prunedFor(design), accent.withCustomColours(CardDesign.presetColours(design), design), design)
        }
    }

    @Test
    fun posterButtonsFollowANewGroundUntilTheirOwnColourIsPicked() {
        val navy = CardOverrides().withCustomColours(CardDesign.presetColours(CardDesign.POSTER).copy(ground = "#10215C"), CardDesign.POSTER)
        assertEquals(posterPresetSurface("#10215C"), navy.palette?.surface)
        val again = navy.withCustomColours(navy.pickedColours(CardDesign.POSTER).copy(ground = "#0F1626"), CardDesign.POSTER)
        assertEquals(posterPresetSurface("#0F1626"), again.palette?.surface)
        val buttons = again.withCustomColours(again.pickedColours(CardDesign.POSTER).copy(surface = "#4A505E"), CardDesign.POSTER)
        val kept = buttons.withCustomColours(buttons.pickedColours(CardDesign.POSTER).copy(ground = "#2A0E14"), CardDesign.POSTER)
        assertEquals("#4A505E", kept.palette?.surface)

        val wine = CardOverrides().withStyle(cardStylesFor(CardDesign.POSTER).first { it.id == "wine" }, CardDesign.POSTER)
        val navyWine = wine.withCustomColours(wine.pickedColours(CardDesign.POSTER).copy(ground = "#10215C"), CardDesign.POSTER)
        assertEquals(posterPresetSurface("#10215C"), navyWine.palette?.surface)
        val wineText = wine.withCustomColours(wine.pickedColours(CardDesign.POSTER).copy(ink = "#FFE9A8"), CardDesign.POSTER)
        assertEquals(wine.palette?.surface, wineText.palette?.surface)
    }

    @Test
    fun theButtonRowsWriteTheButtonsOwnColoursAndLeaveThePaletteAlone() {
        val start = CardOverrides(palette = own, buttons = CardButtons(fill = "glass"))
        val picked = start.withButtonColours(start.buttonColours(CardDesign.BOARD).copy(surface = "#C0FFEE"), CardDesign.BOARD)
        assertEquals(CardButtons(fill = "glass", colour = "#C0FFEE"), picked.buttons)
        val both = picked.withButtonColours(picked.buttonColours(CardDesign.BOARD).copy(surfaceInk = "#102030"), CardDesign.BOARD)
        assertEquals(CardButtons(fill = "glass", colour = "#C0FFEE", textColour = "#102030"), both.buttons)
        assertEquals(own, picked.palette)
        assertEquals("#C0FFEE", picked.buttonColours(CardDesign.BOARD).surface)
        assertEquals(picked, CardOverrides.fromJson(picked.toJson()))
        assertEquals(picked.buttons, picked.prunedFor(CardDesign.BOARD).buttons)

        val ground = picked.withCustomColours(picked.pickedColours(CardDesign.BOARD).copy(ground = "#0E1A14"), CardDesign.BOARD)
        assertEquals(picked.buttons, ground.buttons)
        assertEquals(own.surface, ground.palette?.surface)

        val scheme = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first()
        assertEquals(CardButtons(fill = "glass"), picked.with(CardOption.COLOURS, scheme.ground, design = CardDesign.BOARD).buttons)
    }

    @Test
    fun aStoredMutedIsKeptUntilTheTextOrBackgroundChanges() {
        val webMuted = CardOverrides(palette = own.copy(muted = "#8899AA"))
        val buttons = webMuted.withCustomColours(webMuted.pickedColours(CardDesign.BOARD).copy(surface = "#F2B84B"), CardDesign.BOARD)
        assertEquals("#8899AA", buttons.palette?.muted)
        val text = webMuted.withCustomColours(webMuted.pickedColours(CardDesign.BOARD).copy(ink = "#FFFFFF"), CardDesign.BOARD)
        assertEquals(mutedFor("#FFFFFF", own.ground!!), text.palette?.muted)
    }
}
