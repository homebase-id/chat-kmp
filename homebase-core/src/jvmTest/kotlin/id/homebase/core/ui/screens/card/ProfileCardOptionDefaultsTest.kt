package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.unit.Density
import id.homebase.core.ui.theme.HomebaseTheme
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import id.homebase.core.image.HomebaseImageData
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.KeyHeader

@OptIn(ExperimentalTestApi::class)
class ProfileCardOptionDefaultsTest {
    private val CATEGORY = "card_category_"

    private val outDir: File? = System.getenv("CARD_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }

    private fun state(design: String) = ProfileCardUiState(
        isCardReady = true,
        cards = listOf(ProfileCard(Uuid.random(), Uuid.random(), CardAudience.Public, design)),
        previewDesign = design,
    )

    private fun panel(
        design: String,
        onOption: (CardOption, String?) -> Unit = { _, _ -> },
        uiState: ProfileCardUiState = state(design),
        onTheme: (CardTheme) -> Unit = {},
        onShuffle: () -> Unit = {},
        onBackdrop: (String, CardBackdrop) -> Unit = { _, _ -> },
        check: ComposeUiTest.() -> Unit,
    ) =
        runDesktopComposeUiTest(width = 780, height = 1688) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                    HomebaseTheme(darkTheme = false, updatesSystemChrome = false) {
                        CardExpressiveTheme {
                            ProfileCardEditorContent(
                                uiState = uiState,
                                mode = EditorMode.Design,
                                onBack = {},
                                onSelect = {},
                                onOption = onOption,
                                onBlockOrder = {},
                                onSave = {},
                                snackbarHostState = remember { SnackbarHostState() },
                                onTheme = onTheme,
                                onShuffle = onShuffle,
                                onBackdrop = onBackdrop,
                            ) { Box(Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
            waitForIdle()
            check()
        }

    private val isOn = SemanticsMatcher("is on") { it.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On }
    private val isSelectedTile = SemanticsMatcher("is a selected tile") {
        it.config.getOrNull(SemanticsProperties.Selected) == true && it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton &&
            it.config.getOrNull(SemanticsProperties.Text) != null
    }
    private val isCategory = SemanticsMatcher("is a category") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(CATEGORY) == true }

    private fun ComposeUiTest.categories(): List<String> =
        onAllNodes(isCategory, useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag].removePrefix(CATEGORY) }

    private fun ComposeUiTest.pick(category: String) {
        onNodeWithTag(CATEGORY + category).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    // A semantic click reaches a tile scrolled out of the pane's view.
    private fun ComposeUiTest.tap(text: String) = onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)

    private fun ComposeUiTest.selected(): List<String> =
        onAllNodes(isOn).fetchSemanticsNodes().map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } } +
            onAllNodes(isSelectedTile).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString("") { t -> t.text } }

    // The labels each open design's preset draws with, from odin-js cards/presets.ts.
    private val presetChips = mapOf(
        CardDesign.BOARD to setOf("Board", "Ocean", "Medium", "Classic", "Circle", "Boxed", "Bar", "Alternates", "Montserrat"),
        CardDesign.DOSSIER to setOf("Dossier", "Onyx", "Medium", "Square", "Rows", "Handles", "Archivo Black", "Space Mono"),
        CardDesign.COLLAGE to setOf("Collage", "Linen", "Medium", "Square", "Boxed", "Wordmarks", "Caveat", "Montserrat"),
        CardDesign.POSTER to setOf("Poster", "Espresso", "Plain", "Icons", "Newsreader"),
        CardDesign.LINKS to setOf("Simple", "Frost", "Medium", "Classic", "Circle", "Boxed", "Icons", "Montserrat"),
    )

    @Test
    fun withNoOverridesEveryOptionRowSelectsWhatTheDesignsPresetDraws() {
        for ((design, expected) in presetChips) panel(design) {
            val seen = mutableSetOf<String>()
            // The theme and background tiles are checked on their own.
            for (category in categories() - setOf("theme", "background")) {
                pick(category)
                onAllNodesWithText("Default").assertCountEquals(0)
                seen += selected()
            }
            assertEquals(expected, seen, "$design selects its own preset values")
        }
    }

    @Test
    fun noTabOffersADefaultChipOrSwatchAndBackgroundSelectsThePresetPattern() {
        val presetBackground = mapOf(
            CardDesign.BOARD to listOf("Pattern", "Circles"), CardDesign.COLLAGE to listOf("Pattern", "Speckle"),
            CardDesign.POSTER to listOf("Plain"), CardDesign.DOSSIER to listOf("Plain"), CardDesign.LINKS to listOf("Plain"),
        )
        val presetAccent = mapOf(
            CardDesign.BOARD to "#4FD1C5", CardDesign.COLLAGE to "#B4553A", CardDesign.POSTER to "#F4F0EA",
            CardDesign.DOSSIER to "#7FD4E8", CardDesign.LINKS to "#1A66D6",
        )
        for ((design, label) in presetBackground) panel(design) {
            for (category in categories()) {
                pick(category)
                onAllNodesWithText("Default").assertCountEquals(0)
                onAllNodesWithContentDescription("Default").assertCountEquals(0)
                if (category == "background") {
                    val selected = onAllNodes(isSelectedTile).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString("") { t -> t.text } }
                    assertEquals(label, selected, "$design selects its preset background")
                }
                if (category == "colours" && CardOption.ACCENT in CardDesignSpecs.of(design)!!.options) {
                    val selected = onAllNodes(isSelectedRadio).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }
                    assertEquals(1, selected.size, "$design accent selection")
                    assertTrue(selected.single().contains(presetAccent.getValue(design)), "$design selects its preset accent: $selected")
                }
            }
        }
    }

    private val isSelectedRadio = SemanticsMatcher("is a selected swatch") {
        it.config.getOrNull(SemanticsProperties.Selected) == true && it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton &&
            it.config.getOrNull(SemanticsProperties.ContentDescription) != null
    }

    @Test
    fun everyPortraitShapeDrawsAGlyphThatDiffersFromTheOthers() {
        panel(CardDesign.BOARD) {
            pick("layout")
            val shapes = listOf("Circle", "Square", "Rounded", "Ellipse")
            val pixels = shapes.associateWith { name ->
                val image = onNodeWithText(name).performScrollTo().captureToImage().toAwtImage()
                outDir?.let { ImageIO.write(image, "png", File(it, "k16-portrait-shape-${name.lowercase()}.png")) }
                image.pixelHash()
            }
            outDir?.let { ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(it, "k16-portrait-row.png")) }
            for (a in shapes) for (b in shapes) if (a < b) assertNotEquals(pixels.getValue(a), pixels.getValue(b), "$a and $b render the same glyph")
            assertTrue(pixels.values.toSet().size == shapes.size)
        }
    }

    // The glyph's silhouette: the pixels of the centre colour across the tile's square picture.
    private fun BufferedImage.pixelHash(): List<Int> {
        val ink = getRGB(width / 2, width / 2)
        return (0 until width).flatMap { y -> (0 until width).map { x -> if (getRGB(x, y) == ink) 1 else 0 } }
    }

    private val isSwatch = SemanticsMatcher("is a swatch") {
        it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton && it.config.contains(SemanticsProperties.ContentDescription)
    }

    @Test
    fun theCategoriesRunThemeLayoutColoursBackgroundButtonsText() {
        panel(CardDesign.BOARD) {
            assertEquals(listOf("theme", "layout", "colours", "background", "buttons", "text"), categories())
            onAllNodesWithText("Presets", substring = true, ignoreCase = true).assertCountEquals(0)
        }
    }

    @Test
    fun themesTabShufflesAndAppliesAThemeAndMarksTheOneInUse() {
        val picked = mutableListOf<String>()
        var shuffles = 0
        val orchard = CARD_THEMES.first { it.id == "orchard" }
        val themed = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides.EMPTY.withTheme(orchard))
        panel(CardDesign.LINKS, uiState = themed, onTheme = { picked += it.id }, onShuffle = { shuffles++ }) {
            pick("theme")
            onNodeWithText("Orchard").assertIsSelected()
            tap("Shuffle")
            tap("Clay")
            assertEquals(1, shuffles)
            assertEquals(listOf("clay"), picked)
        }
    }

    @Test
    fun theEditorOpensOnTheme() {
        panel(CardDesign.BOARD) {
            onNodeWithTag(CATEGORY + "theme").assertIsSelected()
            onNodeWithText("Shuffle").assertExists()
        }
    }

    @Test
    fun aTweakedThemeStaysMarkedEdited() {
        val orchard = CARD_THEMES.first { it.id == "orchard" }
        val tweaked = CardOverrides.EMPTY.withTheme(orchard).with(CardOption.BUTTON_SHADOW, "hard")
        panel(CardDesign.LINKS, uiState = state(CardDesign.LINKS).copy(previewOverrides = tweaked, startTheme = orchard.id)) {
            onNodeWithText("Edited", useUnmergedTree = true).assertExists()
            assertTrue(onAllNodes(isSelectedTile).fetchSemanticsNodes().isEmpty(), "no theme is picked once tweaked")
        }
        panel(CardDesign.LINKS, uiState = state(CardDesign.LINKS).copy(previewOverrides = tweaked)) {
            onAllNodesWithText("Edited", useUnmergedTree = true).assertCountEquals(0)
        }
    }

    @Test
    fun backgroundShowsOnlyTheChosenStylesChoices() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        val backdrops = mutableListOf<String>()
        panel(CardDesign.LINKS, onOption = { o, v -> calls += o to v }, onBackdrop = { kind, _ -> backdrops += kind }) {
            pick("background")
            onNodeWithText("Plain").assertIsSelected()
            onAllNodesWithText("Dots").assertCountEquals(0)
            onAllNodesWithText("Pool").assertCountEquals(0)
            tap("Pattern")
            tap("Wallpaper")
            assertEquals(listOf<Pair<CardOption, String?>>(CardOption.BACKGROUND to "blobs"), calls)
            assertEquals(listOf(CardBackgrounds.WALLPAPER), backdrops)
        }
        panel(CardDesign.LINKS, uiState = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides(background = "dots"))) {
            pick("background")
            onNodeWithText("Pattern").assertIsSelected()
            onNodeWithText("Dots").assertExists()
            onAllNodesWithText("Pool").assertCountEquals(0)
        }
        val pool = CardOverrides().withBackdrop(CardBackgrounds.WALLPAPER, CardBackdrop(dim = "medium", id = "pool"))
        panel(CardDesign.LINKS, uiState = state(CardDesign.LINKS).copy(previewOverrides = pool)) {
            pick("background")
            onNodeWithText("Wallpaper").assertIsSelected()
            onNodeWithText("Pool").assertExists()
            onAllNodesWithText("Dots").assertCountEquals(0)
        }
    }

    @Test
    fun noReadableGradientSaysWhyInsteadOfHidingTheTile() {
        val grey = CardOverrides(palette = CardPalette(ink = "#8A8A8A", accent = "#8A8A8A"))
        assertTrue(gradientsReadableWith(Color(hexToArgb("#8A8A8A")), Color(hexToArgb("#8A8A8A"))).isEmpty(), "the fixture's ink reads on no gradient")
        panel(CardDesign.LINKS, uiState = state(CardDesign.LINKS).copy(previewOverrides = grey)) {
            pick("background")
            onNodeWithText("Gradient").assertIsNotEnabled()
            onNodeWithText("No gradient keeps your text readable with these colours.").assertExists()
        }
    }

    @Test
    fun backgroundOffersOnlyWhatTheWebOverrideListAcceptsBesideThePreset() {
        val web = setOf("none", "circles", "blobs", "dots", "waves", "lines", "rings", "grid", "checker", "zigzag", "confetti", "contours", "halftone", "sparkles", "gradient", "photo", "wallpaper")
        for (design in listOf(CardDesign.BOARD, CardDesign.COLLAGE, CardDesign.POSTER, CardDesign.DOSSIER, CardDesign.LINKS)) {
            val extra = CardBackgrounds.variantsFor(design).toSet() - CardBackgrounds.presetFor(design)
            assertTrue(web.containsAll(extra), "$design offers non-web backgrounds: ${extra - web}")
        }
        assertEquals(null, CardBackgrounds.known("speckle"))
    }

    @Test
    fun backgroundTilesSendNullForThePresetAndTheIdOtherwise() {
        for ((design, presetLabel, other, otherId) in listOf(
            listOf(CardDesign.BOARD, "Circles", "Dots", "dots"),
            listOf(CardDesign.COLLAGE, "Speckle", "Blobs", "blobs"),
        )) {
            val calls = mutableListOf<Pair<CardOption, String?>>()
            panel(design, onOption = { o, v -> calls += o to v }) {
                pick("background")
                tap(presetLabel)
                tap(other)
                assertEquals(listOf(CardOption.BACKGROUND to null, CardOption.BACKGROUND to otherId), calls, design)
            }
        }
    }

    @Test
    fun accentSwatchesSendNullForThePresetAndTheHexOtherwise() {
        for ((design, preset) in listOf(CardDesign.BOARD to "#4FD1C5", CardDesign.COLLAGE to "#B4553A")) {
            val calls = mutableListOf<Pair<CardOption, String?>>()
            panel(design, onOption = { o, v -> calls += o to v }) {
                pick("colours")
                val descriptions = onAllNodes(isSwatch).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }
                val presetDesc = descriptions.single { it.contains(preset, ignoreCase = true) }
                val otherDesc = descriptions.first { it != presetDesc }
                onNodeWithContentDescription(presetDesc).performSemanticsAction(SemanticsActions.OnClick)
                onNodeWithContentDescription(otherDesc).performSemanticsAction(SemanticsActions.OnClick)
                val hex = Regex("#[0-9A-Fa-f]{6}").find(otherDesc)!!.value
                assertEquals(listOf(CardOption.ACCENT to null, CardOption.ACCENT to hex), calls, design)
            }
        }
    }

    private val isTile = SemanticsMatcher("is a tile") {
        it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton && it.config.contains(SemanticsProperties.Text)
    }

    // The header's layout, size and shape groups, then the content style, with the design's own value picked in each.
    @Test
    fun withNoOverridesTheHeaderAndContentStyleTilesPickThePreset() {
        panel(CardDesign.LINKS) {
            pick("layout")
            val picked = onAllNodes(isTile).fetchSemanticsNodes().filter { it.config[SemanticsProperties.Selected] }
            assertEquals(listOf("Simple", "Classic", "Medium", "Circle"), picked.map { it.config[SemanticsProperties.Text].joinToString("") { t -> t.text } })
            pick("buttons")
            // Fill, corners and shadow lead, then the link styles.
            val styles = onAllNodes(isTile).fetchSemanticsNodes().takeLast(CardDesignSpecs.PRESENTATIONS.size)
            assertEquals(listOf(true) + List(styles.size - 1) { false }, styles.map { it.config[SemanticsProperties.Selected] }, "the preset style leads and alone is picked")
            assertEquals(1, onAllNodes(isTile).fetchSemanticsNodes().count { it.config[SemanticsProperties.Selected] }, "no button fill, corners or shadow is picked")
        }
    }

    @Test
    fun thePresetsValueLeadsEveryFontRowAndIsSelectedWithNoOverrides() {
        for (design in presetChips.keys) panel(design) {
            pick("text")
            val fonts = CardDesignSpecs.FONTS.size
            val tiles = onAllNodes(isTile).fetchSemanticsNodes().map { it.config[SemanticsProperties.Selected] }
            assertTrue(tiles.size % fonts == 0 && tiles.isNotEmpty(), "$design: ${tiles.size} font tiles")
            for (row in tiles.chunked(fonts)) assertEquals(listOf(true) + List(fonts - 1) { false }, row, "$design: the preset font is not first and alone selected")
        }
    }

    @Test
    fun pickingThePresetValueSendsNullAndAnotherSendsItsId() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        panel(CardDesign.COLLAGE, onOption = { o, v -> calls += o to v }) {
            pick("layout")
            tap("Circle")
            tap("Square")
            assertEquals(listOf(CardOption.PORTRAIT_SHAPE to "circle", CardOption.PORTRAIT_SHAPE to null), calls)
        }
    }

    @Test
    fun photoSizeIsThreeChoicesAndMediumSendsNull() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        panel(CardDesign.LINKS, onOption = { o, v -> calls += o to v }) {
            pick("layout")
            tap("Small")
            tap("Large")
            tap("Medium")
            assertEquals(listOf(CardOption.PORTRAIT_SIZE to "small", CardOption.PORTRAIT_SIZE to "large", CardOption.PORTRAIT_SIZE to null), calls)
        }
    }

    @Test
    fun aHeroOffersTheCoverAndDropsThePortraitRows() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        val cover = HomebaseImageData(driveId = SystemDriveConstants.homePageConfigDrive.alias, fileId = Uuid.random(), payloadKey = "hdr", isEncrypted = false, lastModified = null, keyHeader = KeyHeader.empty())
        val hero = state(CardDesign.LINKS).copy(headerImage = cover, previewOverrides = CardOverrides(header = CardHeader(CardHeaders.HERO)))
        panel(CardDesign.LINKS, onOption = { o, v -> calls += o to v }, uiState = hero) {
            pick("layout")
            assertTrue(onAllNodesWithText("Small").fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithText("Square").fetchSemanticsNodes().isEmpty())
            tap("Home page cover")
            assertEquals(listOf<Pair<CardOption, String?>>(CardOption.HEADER_SOURCE to CardHeaders.COVER), calls)
        }
    }

    @Test
    fun noCoverMeansNoHeaderPhotoRow() {
        val banner = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides(header = CardHeader("banner")))
        panel(CardDesign.LINKS, uiState = banner) {
            pick("layout")
            assertTrue(onAllNodesWithText("Home page cover").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun aDesignWithoutAPortraitOffersNoPhotoSize() {
        panel(CardDesign.POSTER) {
            pick("layout")
            onAllNodesWithText("Photo size").assertCountEquals(0)
        }
    }
}
