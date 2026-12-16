package id.homebase.core.ui.screens.card

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardColourSchemeTest {

    private val schemes = CardDesign.all.flatMap { design -> CardDesignSpecs.of(design)!!.schemes.map { design to it } }

    private fun luminance(hex: String): Double {
        val argb = hexToArgb(hex)
        val rgb = listOf(16, 8, 0).map { (argb shr it and 0xFF) / 255.0 }
        val (r, g, b) = rgb.map { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(a: String, b: String): Double {
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test
    fun everySchemeReadsAtWcagAa() {
        for ((design, scheme) in schemes) {
            assertTrue(contrast(scheme.ink, scheme.ground) >= 4.5, "$design/${scheme.id} ink on ground")
            assertTrue(contrast(scheme.surfaceInk, scheme.surface) >= 4.5, "$design/${scheme.id} surfaceInk on surface")
            assertTrue(contrast(scheme.muted, scheme.ground) >= 3.0, "$design/${scheme.id} muted on ground")
        }
    }

    @Test
    fun schemesAreWhatTheWebAcceptsAndFindableByGround() {
        val hex = Regex("^#[0-9a-fA-F]{6}$")
        for ((design, scheme) in schemes) {
            listOf(scheme.ground, scheme.ink, scheme.muted, scheme.surface, scheme.surfaceInk).forEach {
                assertTrue(hex.matches(it), "$design/${scheme.id}: $it")
            }
            assertEquals(scheme, CardDesignSpecs.schemeByGround(scheme.ground.lowercase()))
        }
        assertEquals(schemes.size, schemes.map { it.second.ground.uppercase() }.toSet().size)
        for (design in CardDesign.all) {
            val spec = CardDesignSpecs.of(design)!!
            assertEquals(CardOption.COLOURS in spec.options, spec.schemes.isNotEmpty(), design)
            // Five to seven original schemes, plus up to three Tonal variations; Collage and Links carry ten.
            assertTrue(spec.schemes.size in 5..10, design)
            assertEquals(spec.schemes.size, spec.schemes.map { it.id }.toSet().size, "$design ids")
        }
    }

    // Every ground a card could have saved before the Tonal variations were added; each is still offered, unchanged.
    private val originalGrounds = mapOf(
        CardDesign.POSTER to listOf("#0F1626", "#2A0E14", "#0E1E16", "#10215C", "#3A1708"),
        CardDesign.BOARD to listOf("#1E5B45", "#5B2A6E", "#9A3B26", "#23262B", "#DCEBFA", "#F7E7A6", "#F6D6D9"),
        CardDesign.COLLAGE to listOf("#DDE5D3", "#DCE6F0", "#F3DCDC", "#E6DFF0", "#C9A882", "#1F1C19", "#EDEDED"),
        CardDesign.DOSSIER to listOf("#0D1B2A", "#0F1A14", "#1C0F10", "#2A2D33", "#F4F1EA", "#12355B", "#E8DCC6"),
        CardDesign.LINKS to listOf("#1B1F24", "#DDF0E6", "#FBE3D6", "#E7E3F7", "#14213D", "#F8F2C8"),
    )

    @Test
    fun theOriginalSchemesComeFirstInTheirOrderAndACardSavedOnOneKeepsIt() {
        for ((design, grounds) in originalGrounds) {
            val spec = CardDesignSpecs.of(design)!!
            assertEquals(grounds, spec.schemes.take(grounds.size).map { it.ground }, design)
            for (scheme in spec.schemes) {
                val saved = CardOverrides(palette = scheme.applyTo(CardPalette(accent = scheme.accents.first().takeIf { CardOption.ACCENT in spec.options })))
                assertEquals(saved, CardOverrides.fromJson(saved.toJson()).prunedFor(design), "$design/${scheme.id}")
            }
        }
    }

    // odin-js presets.ts: ground, ink and surface each page draws with nothing set; Poster's surface is translucent, so it never matches a hex.
    private val ownLook = mapOf(
        CardDesign.POSTER to Triple("#14120F", "#F4F0EA", null),
        CardDesign.BOARD to Triple("#1F4E8C", "#FFFFFF", "#FFFFFF"),
        CardDesign.COLLAGE to Triple("#F3EADB", "#3A2E22", "#FFFFFF"),
        CardDesign.DOSSIER to Triple("#0E1013", "#E9ECF1", "#22262E"),
        CardDesign.LINKS to Triple("#F1F3F6", "#1B1F24", "#FFFFFF"),
        CardDesign.BENTO to Triple("#ECEEE8", "#1D211C", "#FFFFFF"),
        CardDesign.COVER to Triple("#F2EDE4", "#1A1714", "#FFFFFF"),
        CardDesign.PASS to Triple("#D7E2EC", "#12202E", "#FFFFFF"),
        CardDesign.TABS to Triple("#F6EFE6", "#2B2118", "#FFFDF9"),
        CardDesign.SPINE to Triple("#FAFAF7", "#121212", "#FFFFFF"),
        CardDesign.MONO to Triple("#F4F1EA", "#26221C", "#FFFFFF"),
    )

    @Test
    fun noSchemeRepeatsItsDesignsOwnLook() {
        for ((design, scheme) in schemes) {
            val (ground, ink, surface) = ownLook.getValue(design)
            val same = scheme.ground.equals(ground, true) && scheme.ink.equals(ink, true) && (surface == null || scheme.surface.equals(surface, true))
            assertTrue(!same, "$design/${scheme.id} is the same swatch as the design's own style")
        }
    }

    @Test
    fun aSchemeAndTheAccentAreSetAndClearedIndependently() {
        val forest = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first()
        val both = CardOverrides().with(CardOption.COLOURS, forest.ground).with(CardOption.ACCENT, "#F2B84B")
        assertEquals(forest.applyTo(CardPalette(accent = "#F2B84B")), both.palette)
        assertEquals(forest.ground, both.valueOf(CardOption.COLOURS))

        assertEquals(forest.applyTo(null), both.with(CardOption.ACCENT, null).palette)
        assertEquals(CardPalette(accent = "#F2B84B"), both.with(CardOption.COLOURS, null, design = CardDesign.BOARD).palette)
        assertNull(both.with(CardOption.COLOURS, null).with(CardOption.ACCENT, null).palette)
    }

    @Test
    fun resettingToThePresetDropsAnAccentThePresetDoesNotOffer() {
        val slate = CardDesignSpecs.of(CardDesign.LINKS)!!.schemes.first { it.id == "slate" }
        val links = CardOverrides().with(CardOption.COLOURS, slate.ground).with(CardOption.ACCENT, "#7FD4E8")
        assertNull(links.with(CardOption.COLOURS, null, design = CardDesign.LINKS).palette)
    }

    @Test
    fun switchingDesignKeepsAColourSetWhereItReadsAndDropsItWithItsAccentWhereItDoesNot() {
        val blush = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first { it.id == "blush" }
        val board = CardOverrides().with(CardOption.COLOURS, blush.ground).with(CardOption.ACCENT, "#9BE3B8")
        assertEquals(blush.ground, board.switchedTo(CardDesign.LINKS).valueOf(CardOption.COLOURS))
        assertNull(board.switchedTo(CardDesign.POSTER).palette)
        val legacy = CardOverrides(palette = CardPalette(accent = "#123456"))
        assertEquals("#123456", legacy.prunedFor(CardDesign.LINKS).palette?.accent)
    }

    @Test
    fun aSavedSchemeRoundTripsThroughTheStoredJson() {
        val paper = CardDesignSpecs.of(CardDesign.DOSSIER)!!.schemes.first { it.id == "paper" }
        val saved = CardOverrides().with(CardOption.COLOURS, paper.ground).with(CardOption.ACCENT, "#8B7CF6")
        val read = CardOverrides.fromJson(saved.toJson())
        assertEquals(saved, read)
        assertEquals(paper.ground, read.prunedFor(CardDesign.DOSSIER).valueOf(CardOption.COLOURS))
    }

    @Test
    fun anotherDesignsSchemeStaysOnlyWhereItReads() {
        val blush = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first { it.id == "blush" }
        val board = CardOverrides().with(CardOption.COLOURS, blush.ground).with(CardOption.ACCENT, "#F2B84B")
        assertEquals(board, board.prunedFor(CardDesign.DOSSIER))
        assertNull(board.prunedFor(CardDesign.POSTER).palette)
        assertEquals(board, board.prunedFor(CardDesign.BOARD))

        val unchecked = CardOverrides(palette = CardPalette(ground = "#123456", ink = "#FFFFFF", accent = "#F2B84B"))
        assertEquals(CardPalette(accent = "#F2B84B"), unchecked.prunedFor(CardDesign.COLLAGE).palette)
    }

    @Test
    fun everySchemeOffersItsOwnReadableAccents() {
        val hex = Regex("^#[0-9a-fA-F]{6}$")
        for ((design, scheme) in schemes) {
            assertTrue(scheme.accents.size in 4..6, "$design/${scheme.id}")
            assertEquals(scheme.accents.size, scheme.accents.map { it.uppercase() }.toSet().size, "$design/${scheme.id} duplicates")
            for (accent in scheme.accents) {
                assertTrue(hex.matches(accent), "$design/${scheme.id}: $accent")
                assertTrue(contrast(accent, scheme.ground) >= 3.0, "$design/${scheme.id} accent $accent on ground")
            }
        }
        assertEquals(schemes.size, schemes.map { it.second.accents }.toSet().size)
    }

    @Test
    fun theAccentsOnOfferFollowTheActiveScheme() {
        val spec = CardDesignSpecs.of(CardDesign.BOARD)!!
        val plum = spec.schemes.first { it.id == "plum" }
        assertEquals(plum.accents, CardDesignSpecs.accentsFor(CardDesign.BOARD, plum.ground))
        assertEquals(plum.accents, CardDesignSpecs.accentsFor(CardDesign.BOARD, plum.ground.lowercase()))
        assertEquals(spec.schemes.first().accents, CardDesignSpecs.accentsFor(CardDesign.BOARD, null))
    }

    @Test
    fun changingSchemeKeepsAnAccentTheNewSchemeOffersAndOtherwiseFallsBack() {
        val spec = CardDesignSpecs.of(CardDesign.BOARD)!!
        val forest = spec.schemes.first { it.id == "forest" }
        val charcoal = spec.schemes.first { it.id == "charcoal" }
        val shared = forest.accents.first { it in charcoal.accents }
        val kept = CardOverrides().with(CardOption.COLOURS, forest.ground).with(CardOption.ACCENT, shared)
            .with(CardOption.COLOURS, charcoal.ground)
        assertEquals(shared, kept.valueOf(CardOption.ACCENT))

        val onlyForest = forest.accents.first { it !in charcoal.accents }
        val fell = CardOverrides().with(CardOption.COLOURS, forest.ground).with(CardOption.ACCENT, onlyForest)
            .with(CardOption.COLOURS, charcoal.ground)
        assertEquals(charcoal.accents.first(), fell.valueOf(CardOption.ACCENT))
        assertEquals(charcoal.ground, fell.valueOf(CardOption.COLOURS))

        val preset = CardOverrides().with(CardOption.COLOURS, forest.ground).with(CardOption.COLOURS, charcoal.ground)
        assertNull(preset.valueOf(CardOption.ACCENT))
    }

    @Test
    fun aSavedAccentOutsideEverySetStillSurvivesLoadingAndPruning() {
        val legacy = "#123ABC"
        val board = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first()
        val saved = CardOverrides().with(CardOption.COLOURS, board.ground).with(CardOption.ACCENT, legacy)
        val read = CardOverrides.fromJson(saved.toJson()).prunedFor(CardDesign.BOARD)
        assertEquals(legacy, read.valueOf(CardOption.ACCENT))
    }
}
