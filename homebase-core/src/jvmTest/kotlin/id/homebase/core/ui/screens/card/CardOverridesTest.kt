package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

class CardOverridesTest {

    private val everything = CardOverrides(
        palette = CardPalette(ground = "#112233", accent = "#ABCDEF"),
        type = CardTypeface(display = "caveat", text = "newsreader", label = "space-mono", displayCase = "upper"),
        portraits = listOf(CardPortrait(source = "photo", shape = "square", ring = 2.0, tilt = -5.0)),
        blocks = listOf(CardBlock("posts", "row"), CardBlock("links")),
        socials = "handles",
    )

    // Same object the web's applyOverrides reads; keep in step with odin-js cards/overrides.ts.
    private val golden = """{"palette":{"ground":"#112233","accent":"#ABCDEF"},""" +
        """"type":{"display":"caveat","text":"newsreader","label":"space-mono","displayCase":"upper"},""" +
        """"portraits":[{"source":"photo","shape":"square","ring":2,"tilt":-5}],""" +
        """"blocks":[{"kind":"posts","presentation":"row"},{"kind":"links"}],"socials":"handles"}"""

    @Test
    fun overridesSerialiseToExactlyTheWebSchema() {
        assertEquals(golden, cardJson.encodeToString(CardOverrides.serializer(), everything))
        assertEquals(everything, CardOverrides.fromJson(cardJson.parseToJsonElement(golden).jsonObject))
    }

    @Test
    fun fieldChoicesRoundTripAndAnUndecodableListDropsOnlyItself() {
        val chosen = everything.copy(fields = CardFields(order = listOf("b", "a"), hidden = listOf("c")))
        val json = cardJson.encodeToString(CardOverrides.serializer(), chosen)
        assertTrue(json.endsWith(""","fields":{"order":["b","a"],"hidden":["c"]}}"""), json)
        assertEquals(chosen, CardOverrides.fromJson(cardJson.parseToJsonElement(json).jsonObject))
        assertEquals(golden, cardJson.encodeToString(CardOverrides.serializer(), everything))

        val stored = cardJson.parseToJsonElement("""{"socials":"bar","fields":{"order":"x","hidden":["c",7]}}""").jsonObject
        assertEquals(CardOverrides(socials = "bar", fields = CardFields(hidden = listOf("c"))), CardOverrides.fromJson(stored))
        assertEquals(chosen.fields, chosen.prunedFor("board").fields)
        assertEquals(chosen.fields, chosen.prunedFor("hologram").fields)
    }

    @Test
    fun theRenderPayloadCarriesOverridesAndAudienceAtTheTopLevel() {
        val payload = CardPayload(
            design = "board",
            data = CardData(odinId = "frodo.dotyou.cloud"),
            audience = CardAudiencePayload("circle"),
            overrides = CardOverrides(socials = "bar"),
        )
        val json = cardJson.parseToJsonElement(payload.toJson()).jsonObject
        assertEquals(setOf("design", "data", "audience", "overrides"), json.keys)
        assertEquals(JsonPrimitive("bar"), json.getValue("overrides").jsonObject["socials"])
    }

    @Test
    fun noOverridesIsOmittedFromThePayload() {
        val json = CardPayload("board", CardData(odinId = "a.b")).toJson()
        assertTrue("overrides" !in cardJson.parseToJsonElement(json).jsonObject)
    }

    @Test
    fun aColourThatIsNotRrggbbDropsLikeOnTheWebAndTheAccentFallsBackToTheDesigns() {
        val stored = cardJson.parseToJsonElement("""{"palette":{"ground":"#fff","accent":"red","ink":"#0A0B0C"}}""").jsonObject

        val read = CardOverrides.fromJson(stored)

        assertEquals(CardPalette(ink = "#0A0B0C"), read.palette)
        assertEquals(cardAccentArgb(CardDesign.BOARD, CardOverrides.EMPTY), cardAccentArgb(CardDesign.BOARD, read))
    }

    @Test
    fun unknownStoredKeysAndUndecodableValuesReadAsWhatTheyCanBe() {
        val future = buildJsonObject { put("socials", "bar"); put("sparkle", "yes") }
        assertEquals(CardOverrides(socials = "bar", extra = buildJsonObject { put("sparkle", "yes") }), CardOverrides.fromJson(future))
    }

    @Test
    fun aStoredCardKeepsFieldItemsAndUnknownKeysThroughAnEditAndSave() = runTest {
        val stored = cardJson.parseToJsonElement(
            """{"palette":{"accent":"#112233"},"featuredLink":{"id":"a1"},""" +
                """"fields":{"hidden":["x"],"items":[{"id":"h1","kind":"header","text":"About"},{"id":"t1","kind":"text","text":"Hi"}],"future":7}}""",
        ).jsonObject
        val store = FakeCardStore(listOf(profileCardAttribute(buildJsonObject { put("design", "board"); put("overrides", stored) })))
        val repository = CardRepository(store)

        val edited = CardOverrides.fromJson(stored).with(CardOption.ACCENT, "#ABCDEF").prunedFor("board")
        assertTrue(repository.savePublic(CardDesign.BOARD, edited))

        val written = store.writes.single().data["overrides"]!!.jsonObject
        assertEquals("#ABCDEF", written["palette"]!!.jsonObject["accent"]!!.jsonPrimitive.content)
        assertEquals(stored["featuredLink"], written["featuredLink"])
        val fields = written["fields"]!!.jsonObject
        assertEquals(stored["fields"]!!.jsonObject["items"], fields["items"])
        assertEquals(stored["fields"]!!.jsonObject["future"], fields["future"])
        assertEquals(stored["fields"]!!.jsonObject["hidden"], fields["hidden"])
    }

    @Test
    fun aThemeAndAnUnknownDesignKeepTheStoredExtrasButANewCircleStartsWithoutThem() {
        val stored = CardOverrides.fromJson(cardJson.parseToJsonElement("""{"featuredLink":1,"fields":{"items":[1]}}""").jsonObject)
        assertEquals(stored.extra, stored.prunedFor("hologram").extra)
        assertEquals(stored.fields, stored.prunedFor("hologram").fields)
        val theme = CARD_THEMES.first()
        assertEquals(stored.extra, stored.withTheme(theme, theme.design).extra)
        assertEquals(stored.fields!!.extra, stored.withTheme(theme, theme.design).fields!!.extra)
        assertTrue(stored.fields.startingBlank(emptyList())?.extra.orEmpty().isEmpty())
    }

    @Test
    fun aNewCircleCardStartsWithNoFeaturedLink() {
        assertNull(CardFields(featured = "5b0e8a3c-9d41-4f3a-8c6e-2a7d1f9b4e10").startingBlank(emptyList()))
    }

    @Test
    fun oneUndecodableValueDropsOnlyItselfAndASaveKeepsTheSiblings() = runTest {
        val stored = cardJson.parseToJsonElement(
            """{"palette":"x","socials":"bar","portraits":[{"shape":"circle","tilt":2.5,"tape":"true","mono":"false"},"junk"],""" +
                """"blocks":[{"presentation":"row"},{"kind":"links","presentation":7},{"kind":"posts"}]}""",
        ).jsonObject
        val read = CardOverrides.fromJson(stored)

        assertNull(read.palette)
        assertEquals("bar", read.socials)
        assertNull(read.portraits!!.first().tape)
        assertNull(read.portraits.first().mono)
        assertEquals(listOf(CardPortrait(shape = "circle", tilt = 2.5)), read.portraits)
        assertEquals(listOf(CardBlock("links"), CardBlock("posts")), read.blocks)

        val store = FakeCardStore(listOf(profileCardAttribute(buildJsonObject { put("design", "board"); put("overrides", stored) })))
        assertTrue(CardRepository(store).savePublic(CardDesign.BOARD))
        val kept = store.writes.single().data["overrides"]!!.jsonObject
        assertEquals("bar", kept["socials"]!!.jsonPrimitive.content)
        assertEquals(
            """[{"shape":"circle","tilt":2.5}]""",
            kept["portraits"].toString(),
        )
    }

    private fun fieldOf(option: CardOption): String = when (option) {
        CardOption.COLOURS -> "palette.ground"
        CardOption.BACKGROUND -> "background"
        CardOption.ACCENT -> "palette.accent"
        CardOption.DISPLAY_FONT -> "type.display"
        CardOption.TEXT_FONT -> "type.text"
        CardOption.PORTRAIT_SHAPE -> "portraits[].shape"
        CardOption.PORTRAIT_SIZE -> "portraits[].size"
        CardOption.HEADER_LAYOUT -> "header.layout"
        CardOption.HEADER_SOURCE -> "header.source"
        CardOption.SOCIALS_STYLE -> "socials"
        CardOption.BLOCK_ORDER -> "blocks[].kind"
        CardOption.BLOCK_STYLE -> "blocks[].presentation"
        CardOption.BUTTON_FILL -> "buttons.fill"
        CardOption.BUTTON_CORNERS -> "buttons.corners"
        CardOption.BUTTON_SHADOW -> "buttons.shadow"
    }

    private fun resolves(descriptor: SerialDescriptor, path: String): Boolean {
        var current = descriptor
        for (part in path.split(".")) {
            val list = part.endsWith("[]")
            val index = current.getElementIndex(part.removeSuffix("[]"))
            if (index < 0) return false
            current = current.getElementDescriptor(index).let { if (list) it.getElementDescriptor(0) else it }
        }
        return true
    }

    @Test
    fun everyDeclaredOptionMapsToAFieldOfCardOverrides() {
        for (design in CardDesign.all) {
            val spec = requireNotNull(CardDesignSpecs.of(design)) { "no spec for $design" }
            assertTrue(spec.options.isNotEmpty(), design)
            for (option in spec.options) {
                val path = fieldOf(option)
                assertTrue(resolves(CardOverrides.serializer().descriptor, path), "$design/$option -> $path")
            }
            assertEquals(spec.options.contains(CardOption.PORTRAIT_SHAPE), spec.portraitSlots > 0, design)
        }
    }

    @Test
    fun portraitSizeIsValidatedAndEditingItKeepsTheRestOfThePortrait() {
        fun read(size: String) = CardOverrides.fromJson(Json.parseToJsonElement("""{"portraits":[{"shape":"circle","size":"$size"}]}""").jsonObject).portraits!!.single()
        assertEquals("large", read("large").size)
        assertNull(read("huge").size)
        assertEquals("circle", read("huge").shape)

        val edited = everything.with(CardOption.PORTRAIT_SIZE, "small")
        assertEquals(everything.portraits!!.single().copy(size = "small"), edited.portraits!!.single())
        assertEquals(everything.portraits, edited.with(CardOption.PORTRAIT_SIZE, null).portraits)
        assertNull(CardOverrides.EMPTY.with(CardOption.PORTRAIT_SIZE, "large").with(CardOption.PORTRAIT_SIZE, null).portraits)
        assertEquals(everything.portraits.single().copy(shape = "ellipse"), everything.with(CardOption.PORTRAIT_SHAPE, "ellipse").portraits!!.single())

        assertNull(CardOverrides.EMPTY.with(CardOption.PORTRAIT_SIZE, "large").prunedFor(CardDesign.POSTER).portraits)
        assertEquals(listOf(CardPortrait(size = "large")), CardOverrides.EMPTY.with(CardOption.PORTRAIT_SIZE, "large").prunedFor(CardDesign.LINKS).portraits)
        assertEquals(listOf(CardPortrait(shape = "square", size = "large"), CardPortrait()), everything.with(CardOption.PORTRAIT_SIZE, "large").prunedFor(CardDesign.COLLAGE).portraits)
    }

    @Test
    fun aDesignKeepsOnlyTheOptionsItExposes() {
        val poster = everything.prunedFor(CardDesign.POSTER)
        assertNull(poster.palette)
        assertNull(poster.portraits)
        assertEquals(CardTypeface(display = "caveat", text = "newsreader"), poster.type)
        assertEquals(listOf(CardBlock("links"), CardBlock("moments"), CardBlock("posts", "row")), poster.blocks)
        assertEquals("handles", poster.socials)

        val collage = everything.prunedFor(CardDesign.COLLAGE)
        assertEquals(CardPalette(accent = "#ABCDEF"), collage.palette)
        assertEquals(listOf(CardBlock("links"), CardBlock("moments"), CardBlock("posts", "row")), collage.blocks)
        assertEquals(listOf(CardPortrait(shape = "square"), CardPortrait()), collage.portraits)

        val dossier = everything.prunedFor(CardDesign.DOSSIER)
        assertEquals(CardPalette(accent = "#ABCDEF"), dossier.palette)
        assertEquals(listOf(CardPortrait(shape = "square")), dossier.portraits)

        assertEquals(CardOverrides.EMPTY, everything.prunedFor("hologram"))
    }

    @Test
    fun orderToolOnlyOffersWhatTheDesignReorders() {
        val collage = CardDesignSpecs.of(CardDesign.COLLAGE)!!
        assertEquals(listOf("links", "moments"), collage.reorderable(hasLinks = true))
        assertEquals(listOf("moments"), collage.reorderable(hasLinks = false))
        assertEquals(listOf("links", "moments"), CardDesignSpecs.of(CardDesign.POSTER)!!.reorderable(hasLinks = true))

        val stored = CardOverrides.EMPTY.withBlockOrder(listOf("links", "moments"))
        val reordered = stored.withShownBlockOrder(listOf("moments"), listOf("moments"))
        assertEquals(listOf("links", "moments"), reordered.blockOrder())
    }

    @Test
    fun blockStyleIsSetOnEverySectionAndClearsBackToThePreset() {
        val styled = CardOverrides.EMPTY.with(CardOption.BLOCK_STYLE, "boxed")
        assertEquals(listOf("links", "moments", "posts").map { CardBlock(it, "boxed") }, styled.blocks)
        assertEquals("boxed", styled.valueOf(CardOption.BLOCK_STYLE))

        val cleared = styled.with(CardOption.BLOCK_STYLE, null)
        assertNull(cleared.valueOf(CardOption.BLOCK_STYLE))
        assertNull(cleared.blocks)

        assertNull(CardOverrides.EMPTY.valueOf(CardOption.BLOCK_STYLE))
        assertNull(everything.valueOf(CardOption.BLOCK_STYLE))
    }

    @Test
    fun reorderingKeepsEachSectionsStyle() {
        val styled = CardOverrides(blocks = listOf(CardBlock("moments", "button"), CardBlock("links", "row"))).withBlockOrder(listOf("links", "moments"))
        assertEquals(
            listOf(CardBlock("links", "row"), CardBlock("moments", "button"), CardBlock("posts", "button")),
            styled.blocks,
        )
        assertEquals(
            listOf("moments", "links"),
            styled.withShownBlockOrder(listOf("links", "moments"), listOf("moments", "links")).blockOrder(),
        )
    }

    @Test
    fun onlyDesignsThatDrawTheStyleKeepItAndEveryDesignKeepsItsOrder() {
        val styled = CardOverrides.EMPTY.withBlockOrder(listOf("moments", "links")).with(CardOption.BLOCK_STYLE, "row")
        for (design in CardDesign.all) {
            val styleable = CardOption.BLOCK_STYLE in CardDesignSpecs.of(design)!!.options
            val pruned = styled.prunedFor(design)
            assertEquals(if (styleable) "row" else null, pruned.valueOf(CardOption.BLOCK_STYLE), design)
            assertEquals(listOf("moments", "links"), pruned.blockOrder(), design)
        }
        assertEquals(CardOverrides.EMPTY, styled.prunedFor("hologram"))
    }

    @Test
    fun stylingThenResettingABoardCardLeavesItsPresetOrder() {
        val board = CardDesignSpecs.of(CardDesign.BOARD)!!
        val styled = CardOverrides.EMPTY.with(CardOption.BLOCK_STYLE, "row", board.presetOrder)
        assertEquals(listOf("links", "moments"), styled.blockOrder())
        assertEquals("row", styled.valueOf(CardOption.BLOCK_STYLE))

        val reset = styled.with(CardOption.BLOCK_STYLE, null, board.presetOrder)
        assertNull(reset.blocks)
        assertNull(CardOverrides.EMPTY.with(CardOption.BLOCK_STYLE, null, board.presetOrder).blocks)
    }

    @Test
    fun stylingKeepsACustomOrderAndResettingKeepsIt() {
        val custom = CardOverrides.EMPTY.withBlockOrder(listOf("moments", "links"))
        val reset = custom.with(CardOption.BLOCK_STYLE, "row", listOf("links", "moments"))
            .with(CardOption.BLOCK_STYLE, null, listOf("links", "moments"))
        assertEquals(listOf("moments", "links"), reset.blockOrder())
    }

    private fun parse(json: String) = CardOverrides.fromJson(cardJson.parseToJsonElement(json).jsonObject)

    @Test
    fun aBackdropRoundTripsAndOnlyValidFieldsAreRead() {
        val gradient = CardOverrides(background = "gradient", backdrop = CardBackdrop(from = "#112233", to = "#445566", direction = "glow"))
        val json = cardJson.encodeToString(CardOverrides.serializer(), gradient)
        assertEquals("""{"background":"gradient","backdrop":{"from":"#112233","to":"#445566","direction":"glow"}}""", json)
        assertEquals(gradient, parse(json))
        assertEquals(
            CardOverrides(background = "photo", backdrop = CardBackdrop(dim = "strong")),
            parse("""{"background":"photo","backdrop":{"from":"red","source":"banner","dim":"strong"}}"""),
        )
        // A newer kind, or the object an even newer format might send, keeps the preset as today's apps do.
        assertEquals(CardOverrides.EMPTY, parse("""{"background":"video","backdrop":"x"}"""))
        assertEquals(CardOverrides.EMPTY, parse("""{"background":{"kind":"gradient"}}"""))
    }

    @Test
    fun pruningKeepsOnlyTheActiveBackdropAndPosterTakesNone() {
        val both = CardBackdrop(from = "#112233", to = "#445566", direction = "across", source = "header", dim = "light")
        assertEquals(CardBackdrop(source = "header", dim = "light"), CardOverrides(background = "photo", backdrop = both).prunedFor("links").backdrop)
        assertEquals(CardBackdrop(from = "#112233", to = "#445566", direction = "across"), CardOverrides(background = "gradient", backdrop = both).prunedFor("board").backdrop)
        assertEquals(CardOverrides(background = "dots"), CardOverrides(background = "dots", backdrop = both).prunedFor("links"))
        val bold = CardOverrides(background = "dots", backdrop = CardBackdrop(strength = 1.0))
        assertEquals(bold, bold.prunedFor("links"))
        assertEquals(CardOverrides(background = "none"), bold.copy(background = "none").prunedFor("links"))
        assertEquals(CardOverrides.EMPTY, CardOverrides(background = "gradient", backdrop = CardBackdrop(from = "#112233")).prunedFor("links"))
        assertEquals(CardOverrides.EMPTY, CardOverrides(background = "photo", backdrop = both).prunedFor(CardDesign.POSTER))
        assertEquals(CardOverrides(background = "photo"), CardOverrides(background = "photo").prunedFor("dossier"))
    }

    @Test
    fun patternStrengthReadsANumberClampedAndRoundedOrALegacyName() {
        fun strength(raw: String) = CardOverrides.fromJson(Json.parseToJsonElement("""{"background":"dots","backdrop":{"strength":$raw}}""").jsonObject).backdrop?.strength
        assertEquals(0.45, strength("0.45"))
        assertEquals(0.46, strength("0.456"))
        assertEquals(0.1, strength("0"))
        assertEquals(1.0, strength("3"))
        assertEquals(0.3, strength("\"subtle\""))
        assertEquals(0.6, strength("\"medium\""))
        assertEquals(1.0, strength("\"bold\""))
        assertNull(strength("\"loud\""))
        assertNull(strength("true"))
        assertEquals("""{"strength":0.45}""", CardOverrides(background = "dots", backdrop = CardBackdrop(strength = 0.45)).toJson()["backdrop"].toString())
        assertEquals("""{"strength":1}""", CardOverrides(background = "dots", backdrop = CardBackdrop(strength = 1.0)).toJson()["backdrop"].toString())
    }

    @Test
    fun gradientNoiseAndAnimateAreReadOnlyWhenTrueAndOnlyForAGradient() {
        fun read(json: String) = CardOverrides.fromJson(Json.parseToJsonElement(json).jsonObject)
        val on = read("""{"background":"gradient","backdrop":{"from":"#FBD3C4","to":"#F6B6CF","noise":true,"animate":true}}""")
        assertEquals(CardBackdrop(from = "#FBD3C4", to = "#F6B6CF", noise = true, animate = true), on.backdrop)
        assertEquals("""{"from":"#FBD3C4","to":"#F6B6CF","noise":true,"animate":true}""", on.toJson()["backdrop"].toString())
        assertNull(read("""{"background":"gradient","backdrop":{"from":"#FBD3C4","to":"#F6B6CF","noise":false,"animate":"yes"}}""").backdrop!!.noise)
        assertNull(CardOverrides(background = "dots", backdrop = CardBackdrop(strength = 1.0, noise = true)).prunedFor(CardDesign.LINKS).backdrop?.noise)
    }

    @Test
    fun readableGradientsDependOnTheInk() {
        assertTrue(gradientsReadableWith(androidx.compose.ui.graphics.Color.White).isNotEmpty())
        assertTrue(gradientsReadableWith(androidx.compose.ui.graphics.Color(0xFF1B1F24)).isNotEmpty())
        assertTrue(gradientsReadableWith(androidx.compose.ui.graphics.Color(0xFF808080)).isEmpty())
    }

    @Test
    fun aGradientTheInkNoLongerReadsOnIsSwappedForOneItDoes() {
        val pale = CardOverrides(background = "gradient", backdrop = CardBackdrop(from = "#FBD3C4", to = "#F6B6CF", direction = "glow"))
        assertEquals(pale.backdrop, pale.prunedFor(CardDesign.LINKS).backdrop)
        val (dark, accent) = CardDesignSpecs.of(CardDesign.LINKS)!!.schemes.flatMap { s -> s.accents.map { s to it } }.first { (s, a) ->
            val ink = androidx.compose.ui.graphics.Color(hexToArgb(s.ink))
            ink.luminance() > 0.5f && gradientsReadableWith(ink, androidx.compose.ui.graphics.Color(hexToArgb(a))).isNotEmpty()
        }
        val swapped = pale.with(CardOption.COLOURS, dark.ground).with(CardOption.ACCENT, accent).prunedFor(CardDesign.LINKS).backdrop!!
        assertTrue(swapped.from != "#FBD3C4" && swapped.direction == "glow")
        assertTrue(gradientsReadableWith(androidx.compose.ui.graphics.Color.White, androidx.compose.ui.graphics.Color(0xFF2E6FB5)).isEmpty())
    }

    @Test
    fun buttonsAreValidatedPerPartAndEditedOnePartAtATime() {
        fun read(json: String) = CardOverrides.fromJson(Json.parseToJsonElement(json).jsonObject).buttons
        assertEquals(CardButtons("glass", "pill", "hard"), read("""{"buttons":{"fill":"glass","corners":"pill","shadow":"hard"}}"""))
        assertEquals(CardButtons(corners = "square"), read("""{"buttons":{"fill":"neon","corners":"square","shadow":3}}"""))
        assertNull(read("""{"buttons":{"fill":"neon"}}"""))
        assertNull(read("""{"buttons":"pill"}"""))

        val pill = CardOverrides.EMPTY.with(CardOption.BUTTON_CORNERS, "pill")
        assertEquals(CardButtons(corners = "pill"), pill.buttons)
        assertEquals("pill", pill.valueOf(CardOption.BUTTON_CORNERS))
        assertEquals(CardButtons(fill = "outline", corners = "pill"), pill.with(CardOption.BUTTON_FILL, "outline").buttons)
        assertNull(pill.with(CardOption.BUTTON_CORNERS, null).buttons)
    }

    @Test
    fun everyDesignWithButtonsKeepsThemAndTheLabelPresentation() {
        val styled = CardOverrides(buttons = CardButtons("outline", "slight", "soft"))
        for (design in CardDesign.all) {
            val kept = CardOption.BUTTON_FILL in CardDesignSpecs.of(design)!!.options
            assertEquals(styled.buttons.takeIf { kept }, styled.prunedFor(design).buttons, design)
        }
        assertEquals(CardDesign.BANNER_DESIGNS - CardDesign.BENTO, CardDesign.all.filter { CardOption.BUTTON_FILL !in CardDesignSpecs.of(it)!!.options }.toSet())
        assertTrue("label" in CardDesignSpecs.PRESENTATIONS)
        assertTrue(CardDesignSpecs.BUTTON_PRESENTATIONS.all { it in CardDesignSpecs.PRESENTATIONS })
        // The panel draws the corner chips in the fill row, so a design offers all three parts or none.
        val parts = setOf(CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW)
        for (design in CardDesign.all) assertTrue(parts.map { CardDesignSpecs.of(design)!!.options.contains(it) }.toSet().size == 1, design)
    }

    @Test
    fun aHeaderIsWrittenWithItsSourceAndClassicIsNoHeaderAtAll() {
        val hero = CardOverrides.EMPTY.with(CardOption.HEADER_LAYOUT, "hero")
        assertEquals("""{"header":{"layout":"hero","source":"photo"}}""", cardJson.encodeToString(CardOverrides.serializer(), hero))
        val cover = hero.with(CardOption.HEADER_SOURCE, CardHeaders.COVER)
        assertEquals(CardHeader("banner", CardHeaders.COVER), cover.with(CardOption.HEADER_LAYOUT, "banner").header)
        assertEquals(CardHeader("hero"), cover.with(CardOption.HEADER_SOURCE, null).header)
        assertNull(cover.with(CardOption.HEADER_LAYOUT, CardHeaders.CLASSIC).header)
        assertNull(cover.with(CardOption.HEADER_LAYOUT, null).header)
        assertNull(CardOverrides.EMPTY.with(CardOption.HEADER_SOURCE, CardHeaders.COVER).header)
    }

    @Test
    fun aHeaderTheWebWouldNotDrawIsReadAsClassic() {
        fun read(json: String) = CardOverrides.fromJson(cardJson.parseToJsonElement(json).jsonObject).header
        assertEquals(CardHeader("banner", CardHeaders.COVER), read("""{"header":{"layout":"banner","source":"header"}}"""))
        assertEquals(CardHeader("hero"), read("""{"header":{"layout":"hero","source":"video"}}"""))
        for (header in listOf(""""hero"""", """{"layout":"classic"}""", """{"layout":"split"}""", """{"source":"header"}""", """["hero"]""")) {
            assertNull(read("""{"header":$header,"socials":"bar"}"""), header)
        }
    }

    @Test
    fun onlyLinksBoardAndTheBannerDesignsKeepAHeader() {
        val banner = CardOverrides(header = CardHeader("banner", CardHeaders.COVER))
        for (design in CardDesign.all) {
            val kept = design == CardDesign.LINKS || design == CardDesign.BOARD || design in CardDesign.BANNER_DESIGNS
            assertEquals(banner.header.takeIf { kept }, banner.prunedFor(design).header, design)
            assertEquals(banner.header.takeIf { kept }, banner.switchedTo(design).header, design)
        }
        val hero = CardOverrides(header = CardHeader(CardHeaders.HERO, CardHeaders.PHOTO))
        for (design in CardDesign.BANNER_DESIGNS) assertEquals(CardHeader(CardHeaders.BANNER, CardHeaders.PHOTO), hero.switchedTo(design).header, design)
    }

    @Test
    fun aWallpaperKeepsAKnownIdAndDropsAnUnknownOne() {
        val pool = CardOverrides(background = "wallpaper", backdrop = CardBackdrop(dim = "strong", id = "pool"))
        val json = cardJson.encodeToString(CardOverrides.serializer(), pool)
        assertEquals("""{"background":"wallpaper","backdrop":{"dim":"strong","id":"pool"}}""", json)
        assertEquals(pool, parse(json))
        assertEquals(pool, pool.prunedFor(CardDesign.LINKS))
        // An id this app doesn't ship drops the backdrop, so the web keeps the preset.
        val unknown = parse("""{"background":"wallpaper","backdrop":{"id":"moon","dim":"strong"}}""")
        assertEquals(CardBackdrop(dim = "strong"), unknown.backdrop)
        assertEquals(CardOverrides.EMPTY, unknown.prunedFor(CardDesign.LINKS))
        assertEquals(CardOverrides.EMPTY, pool.prunedFor(CardDesign.POSTER))
    }

    @Test
    fun aStrengthCarriesBetweenLinePatternsButNotToABoldOne() {
        val dots = CardOverrides(background = "dots", backdrop = CardBackdrop(strength = 0.3))
        assertEquals(0.3, dots.with(CardOption.BACKGROUND, "waves").backdrop?.strength)
        assertNull(dots.with(CardOption.BACKGROUND, "bold-blobs").backdrop?.strength)
        val blobs = CardOverrides(background = "bold-blobs", backdrop = CardBackdrop(strength = 0.6))
        assertEquals(0.6, blobs.with(CardOption.BACKGROUND, "soft-dots").backdrop?.strength)
        assertNull(blobs.with(CardOption.BACKGROUND, "dots").backdrop?.strength)
    }

    @Test
    fun aPatternColourDoesNotCarryToAStatementPattern() {
        val dots = CardOverrides(background = "dots", backdrop = CardBackdrop(colour = "#FF0000"))
        assertEquals("#FF0000", dots.with(CardOption.BACKGROUND, "waves").backdrop?.colour)
        assertNull(dots.with(CardOption.BACKGROUND, "bold-blobs").backdrop?.colour)
    }

    @Test
    fun theOwnersGradientStaysAsSetWhileAReadyMadeOneIsSwappedForOneThatReads() {
        val custom = CardOverrides(background = "gradient", backdrop = CardBackdrop(from = "#F0F0F0", to = "#FFFFFF"))
        assertEquals(custom.backdrop, custom.prunedFor("links").backdrop)
        val unreadable = GRADIENTS.first { (f, t) -> custom.copy(backdrop = CardBackdrop(from = f, to = t)).prunedFor("links").backdrop?.from != f }
        assertTrue(isPresetGradient(unreadable))
    }

    @Test
    fun aStoredChatBlockIsDroppedOnRead() {
        val stored = parse("""{"blocks":[{"kind":"chat","presentation":"button"},{"kind":"links"},{"kind":"moments"}]}""")
        assertEquals(listOf(CardBlock("links"), CardBlock("moments")), stored.blocks)
        assertTrue(CardDesign.all.none { "chat" in CardDesignSpecs.of(it)!!.presetOrder })
    }
}
