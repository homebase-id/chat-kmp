package id.homebase.core.ui.screens.card

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CardThemesTest {
    @Test
    fun everyThemeSurvivesPruningAndReads() {
        for (theme in CARD_THEMES) {
            assertEquals(theme.overrides, theme.overrides.prunedFor(theme.design), theme.id)
            assertEquals(theme.overrides, CardOverrides.fromJson(theme.overrides.toJson()), theme.id)
            assertTrue(theme.overrides.isReadable(theme.design), theme.id)
        }
    }

    @Test
    fun collagesNameMustReadOnThePrintItCrosses() {
        fun ground(id: String) = CardDesignSpecs.of(CardDesign.COLLAGE)!!.schemes.first { it.id == id }.ground
        val night = CardOverrides.EMPTY.with(CardOption.COLOURS, ground("night"), design = CardDesign.COLLAGE).with(CardOption.ACCENT, "#F2B84B").prunedFor(CardDesign.COLLAGE)
        assertFalse(night.isReadable(CardDesign.COLLAGE))
        val kraft = CardOverrides.EMPTY.with(CardOption.COLOURS, ground("kraft"), design = CardDesign.COLLAGE).with(CardOption.ACCENT, "#6B2A14").prunedFor(CardDesign.COLLAGE)
        assertTrue(kraft.isReadable(CardDesign.COLLAGE))
    }

    @Test
    fun overAWallpaperOnlyTheButtonsAreTheCardsToKeepReadable() {
        val pool = CARD_THEMES.first { it.id == "poolside" }.overrides
        assertTrue(pool.copy(palette = pool.palette!!.copy(ink = "#1E5660")).isReadable(CardDesign.LINKS))
        assertFalse(pool.copy(palette = pool.palette!!.copy(surfaceInk = "#EEEEEE")).isReadable(CardDesign.LINKS))
    }

    @Test
    fun collagesNameOverAWallpaperMustReadOnThePrint() {
        val sage = CardDesignSpecs.of(CardDesign.COLLAGE)!!.schemes.first { it.id == "sage" }.ground
        val card = CardOverrides.EMPTY.with(CardOption.COLOURS, sage, design = CardDesign.COLLAGE).prunedFor(CardDesign.COLLAGE)
        assertFalse(card.withBackdrop(CardBackgrounds.WALLPAPER, wallpaperOf("pool")!!.backdrop(null)).isReadable(CardDesign.COLLAGE))
    }

    @Test
    fun themesAreUniqueAndCoverEveryDesign() {
        assertEquals(CARD_THEMES.size, CARD_THEMES.map { it.id }.toSet().size)
        assertEquals(CARD_THEMES.size, CARD_THEMES.map { it.overrides }.toSet().size)
        assertEquals(CardDesign.all.toSet(), CARD_THEMES.map { it.design }.toSet())
    }

    @Test
    fun applyingAThemeKeepsFieldsAndSectionOrderAndIsThatTheme() {
        val card = CardOverrides(fields = CardFields(hidden = listOf("bio")), header = CardHeader(CardHeaders.BANNER, CardHeaders.COVER))
            .withBlockOrder(listOf("moments", "chat", "links"))
            .with(CardOption.SOCIALS_STYLE, "bar")
            .with(CardOption.PORTRAIT_SIZE, "large")
        for (theme in CARD_THEMES) {
            val themed = card.withTheme(theme)
            assertEquals(card.fields, themed.fields, theme.id)
            assertEquals(card.socials, themed.socials, theme.id)
            assertEquals(card.prunedFor(theme.design).blockOrder(), themed.blockOrder(), theme.id)
            assertEquals(card.prunedFor(theme.design).valueOf(CardOption.PORTRAIT_SIZE), themed.valueOf(CardOption.PORTRAIT_SIZE), theme.id)
            themed.header?.let { assertEquals(CardHeaders.COVER, it.source, theme.id) }
            assertTrue(themed.isTheme(theme, theme.design), theme.id)
            assertTrue(CARD_THEMES.none { it != theme && themed.isTheme(it, theme.design) }, theme.id)
        }
    }

    @Test
    fun anEditAfterAThemeShowsAsCustom() {
        val theme = CARD_THEMES.first { it.design == CardDesign.LINKS }
        val edited = CardOverrides.EMPTY.withTheme(theme).with(CardOption.BUTTON_SHADOW, "hard").prunedFor(theme.design)
        assertTrue(CARD_THEMES.none { edited.isTheme(it, theme.design) })
    }

    @Test
    fun shuffleOnlyYieldsReadableCardsAndKeepsTheContent() {
        val card = CardOverrides(fields = CardFields(hidden = listOf("bio")), socials = "bar", header = CardHeader(CardHeaders.BANNER, CardHeaders.COVER))
            .with(CardOption.PORTRAIT_SIZE, "large")
        for (design in CardDesign.all) {
            val random = Random(design.hashCode())
            repeat(200) {
                val shuffled = card.prunedFor(design).shuffled(design, random)
                assertTrue(shuffled.isReadable(design), "$design $shuffled")
                assertEquals(shuffled, shuffled.prunedFor(design), design)
                assertEquals(shuffled, CardOverrides.fromJson(shuffled.toJson()), design)
                assertTrue(shuffled.header?.layout != CardHeaders.HERO, design)
                assertTrue(shuffled.background != CardBackgrounds.presetFor(design), design)
                assertEquals(card.fields, shuffled.fields)
                assertEquals(card.prunedFor(design).valueOf(CardOption.PORTRAIT_SIZE), shuffled.valueOf(CardOption.PORTRAIT_SIZE), design)
                shuffled.header?.let { assertEquals(CardHeaders.COVER, it.source, design) }
                assertTrue(shuffled != card.prunedFor(design), design)
            }
        }
    }
}
