package id.homebase.core.ui.screens.card

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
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
    fun aStatementPatternReadsWhereverTheInkReadsOnTheGround() {
        assertEquals("#A27130", statementShade("#E8A145"))
        assertEquals("#4D4D4D", statementShade("#000000"))
        val pool = CARD_THEMES.first { it.id == "poolside" }.overrides
        fun card(background: String) = pool.copy(background = background, backdrop = null, palette = pool.palette!!.copy(ground = "#E8A145", ink = "#141414", muted = "#9A6A2E", accent = "#000000"))
        assertTrue(card("soft-dots").isReadable(CardDesign.LINKS))
        assertFalse(card("dots").isReadable(CardDesign.LINKS))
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
            .withBlockOrder(listOf("moments", "links"))
            .with(CardOption.SOCIALS_STYLE, "bar")
            .with(CardOption.PORTRAIT_SIZE, "large")
        for (theme in CARD_THEMES) {
            val themed = card.withTheme(theme, theme.design)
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
    fun aThemeOnItsOwnLayoutIsTheLookCardsWereSavedWith() {
        for (theme in CARD_THEMES) assertEquals(theme.overrides, CardOverrides.EMPTY.withTheme(theme, theme.design), theme.id)
    }

    @Test
    fun aThemeOnAnyLayoutKeepsOnlyWhatThatLayoutShowsAndReads() {
        for (design in CardDesign.all) for (theme in CARD_THEMES) {
            val themed = CardOverrides.EMPTY.withTheme(theme, design)
            assertEquals(themed, themed.prunedFor(design), "${theme.id} on $design")
            assertTrue(themed.isReadable(design), "${theme.id} on $design")
            assertTrue(themed.isTheme(theme, design), "${theme.id} on $design")
            if (!showsButtons(design, themed)) assertEquals(null, themed.buttons, "${theme.id} on $design")
        }
        val poolside = CARD_THEMES.first { it.id == "poolside" }
        assertEquals(null, CardOverrides.EMPTY.withTheme(poolside, CardDesign.POSTER).background, "Poster takes no wallpaper")
        assertEquals(CardBackgrounds.WALLPAPER, CardOverrides.EMPTY.withTheme(poolside, CardDesign.DOSSIER).background)
    }

    @Test
    fun aLookTakenToAnotherLayoutStillReads() {
        for (theme in CARD_THEMES) for (design in CardDesign.all) {
            val moved = theme.overrides.switchedTo(design).readableOn(design)
            assertTrue(moved.isReadable(design), "${theme.id} to $design")
            assertEquals(moved, moved.prunedFor(design), "${theme.id} to $design")
        }
        val unreadableOnCollage = CARD_THEMES.map { it.overrides.switchedTo(CardDesign.COLLAGE) }.first { !it.isReadable(CardDesign.COLLAGE) }
        assertEquals(null, unreadableOnCollage.readableOn(CardDesign.COLLAGE).palette)
    }

    @Test
    fun anEditAfterAThemeShowsAsCustom() {
        val theme = CARD_THEMES.first { it.design == CardDesign.LINKS }
        val edited = CardOverrides.EMPTY.withTheme(theme, theme.design).with(CardOption.BUTTON_SHADOW, "hard").prunedFor(theme.design)
        assertTrue(CARD_THEMES.none { edited.isTheme(it, theme.design) })
    }

    @Test
    fun shuffleAppliesAnotherShownThemeOnTheSameLayoutAndKeepsTheContent() {
        val card = CardOverrides(fields = CardFields(hidden = listOf("bio")), socials = "bar", header = CardHeader(CardHeaders.BANNER, CardHeaders.COVER))
            .withBlockOrder(listOf("links", "moments"))
        for (design in CardDesign.all) {
            val start = card.prunedFor(design)
            val looks = themesFor(design).map { start.withTheme(it, design) }
            val random = Random(design.hashCode())
            repeat(50) {
                val shuffled = start.shuffled(design, random)
                assertTrue(shuffled in looks, design)
                assertNotEquals(start, shuffled, design)
                assertEquals(start.fields, shuffled.fields, design)
                assertEquals(start.socials, shuffled.socials, design)
                assertEquals(start.blockOrder(), shuffled.blockOrder(), design)
            }
        }
    }

    @Test
    fun everyThemeShownOnALayoutAppliesInFullAndLooksItsOwn() {
        assertEquals(CARD_THEMES, themesFor(CardDesign.LINKS))
        for (design in CardDesign.all) {
            val themes = themesFor(design)
            assertTrue(themes.isNotEmpty(), design)
            val looks = themes.map { CardOverrides.EMPTY.withTheme(it, design) }
            assertEquals(looks.size, looks.toSet().size, "$design shows two themes with one look")
            themes.zip(looks).forEach { (theme, look) ->
                assertEquals(theme.overrides.background, look.background, "${theme.id} on $design")
                assertEquals(theme.overrides.palette != null, look.palette != null, "${theme.id} on $design")
                assertTrue(look.isTheme(theme, design), "${theme.id} on $design")
            }
        }
        val dusk = CARD_THEMES.first { it.id == "dusk" }
        val pitch = CARD_THEMES.first { it.id == "pitch" }
        if (CardOverrides.EMPTY.withTheme(dusk, CardDesign.POSTER) == CardOverrides.EMPTY.withTheme(pitch, CardDesign.POSTER)) {
            assertTrue(dusk !in themesFor(CardDesign.POSTER) || pitch !in themesFor(CardDesign.POSTER))
        }
    }
}
