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
    fun shuffleRollsEveryLookButKeepsTheContentAndEveryRollReads() {
        val card = CardOverrides(fields = CardFields(hidden = listOf("bio")), socials = "bar", header = CardHeader(CardHeaders.BANNER, CardHeaders.COVER))
            .withBlockOrder(listOf("links", "chat", "moments"))
        val designs = mutableSetOf<String>()
        for (design in CardDesign.all) {
            val start = card.prunedFor(design)
            val random = Random(design.hashCode())
            repeat(200) {
                val (rolled, shuffled) = start.shuffled(design, random, coverAvailable = true)
                designs += rolled
                assertTrue(shuffled.isReadable(rolled), "$rolled $shuffled")
                assertEquals(shuffled, shuffled.prunedFor(rolled), rolled)
                assertEquals(shuffled, CardOverrides.fromJson(shuffled.toJson()), rolled)
                assertEquals(start.fields, shuffled.fields, rolled)
                assertEquals(start.socials, shuffled.socials, rolled)
                assertEquals(start.blockOrder(), shuffled.blockOrder(), rolled)
                shuffled.header?.source?.let { assertEquals(CardHeaders.COVER, it, rolled) }
                assertTrue(rolled to shuffled != design to start, rolled)
            }
        }
        assertEquals(CardDesign.all.toSet(), designs)
    }

    @Test
    fun aLayoutTileGivesThatLayoutsOwnLookAndKeepsTheContent() {
        val content = CardOverrides(fields = CardFields(hidden = listOf("bio")), socials = "bar").withBlockOrder(listOf("links", "chat", "moments"))
        for (design in CardDesign.all) {
            val (from, edited) = content.prunedFor(design).shuffled(design, Random(design.hashCode()))
            for (target in CardDesign.all) {
                val clean = edited.withDefaultLook(target)
                assertEquals(content.withDefaultLook(target), clean, "$from -> $target")
                assertEquals(content.fields, clean.fields, target)
                assertEquals(content.blockOrder(), clean.blockOrder(), target)
                assertTrue(listOf(clean.palette, clean.type, clean.portraits, clean.background, clean.backdrop, clean.buttons, clean.header).all { it == null }, "$target $clean")
            }
        }
    }

    @Test
    fun shuffleKeepsTheOwnersPhotoBackdrop() {
        val photo = CardOverrides.EMPTY.withBackdrop(CardBackgrounds.PHOTO, CardBackdrop(source = CardBackgrounds.PHOTO)).prunedFor(CardDesign.LINKS)
        assertEquals(CardBackgrounds.PHOTO, photo.background)
        val random = Random(1)
        repeat(50) {
            val (rolled, shuffled) = photo.shuffled(CardDesign.LINKS, random)
            assertTrue(CardBackgrounds.PHOTO in CardBackgrounds.variantsFor(rolled), rolled)
            assertEquals(photo.background, shuffled.background, rolled)
            assertEquals(photo.backdrop, shuffled.backdrop, rolled)
        }
    }
}
