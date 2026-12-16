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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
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
                            ) { Box(Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
            waitForIdle()
            check()
        }

    private val LAYOUT_TAB = "Choose a layout"
    private val THEMES_TAB = "Choose a theme"

    private val isOn = SemanticsMatcher("is on") { it.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On }
    private val isSelectedPreset = SemanticsMatcher("is the selected preset") {
        it.config.getOrNull(SemanticsProperties.Selected) == true && it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton &&
            it.config.getOrNull(SemanticsProperties.Text) != null
    }
    private val isTab = SemanticsMatcher("is a tab") {
        it.config.contains(SemanticsProperties.Selected) && it.config.contains(SemanticsProperties.ContentDescription) && it.config.getOrNull(SemanticsProperties.Role) == null
    }

    private fun ComposeUiTest.selectedPresets(): List<String> =
        onAllNodes(isSelectedPreset).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { t -> t.text } }

    // The tool names, read once on the first tab; later tabs show swatches that look alike.
    private fun ComposeUiTest.tabNames(): List<String> =
        onAllNodes(isTab).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }.filter { it != LAYOUT_TAB && it != THEMES_TAB }

    // An action, not a tap: on a narrow window the toolbar scrolls and a later tool sits off screen.
    private fun ComposeUiTest.pickTab(name: String) {
        onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.selectedChips(): List<String> =
        onAllNodes(isOn).fetchSemanticsNodes().map { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
            text?.takeIf { it.isNotEmpty() } ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()
        } + onAllNodes(isSelectedPreset).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { t -> t.text } }

    // The labels each open design's preset draws with, from odin-js cards/presets.ts.
    private val presetChips = mapOf(
        CardDesign.BOARD to setOf("Ocean", "Medium", "Classic", "Circle", "Pattern", "Boxed", "Solid", "Bar", "Alternates", "Montserrat"),
        CardDesign.DOSSIER to setOf("Onyx", "Medium", "Square", "Plain", "Rows", "Handles", "Archivo Black", "Space Mono"),
        CardDesign.COLLAGE to setOf("Linen", "Medium", "Square", "Pattern", "Boxed", "Solid", "Wordmarks", "Caveat", "Montserrat"),
        CardDesign.POSTER to setOf("Espresso", "Plain", "Icons", "Newsreader"),
        CardDesign.LINKS to setOf("Frost", "Medium", "Classic", "Circle", "Plain", "Boxed", "Solid", "Icons", "Montserrat"),
    )

    @Test
    fun withNoOverridesEveryOptionRowSelectsWhatTheDesignsPresetDraws() {
        for ((design, expected) in presetChips) panel(design) {
            val seen = mutableSetOf<String>()
            for (tab in tabNames()) {
                pickTab(tab)
                onAllNodesWithText("Default").assertCountEquals(0)
                seen += selectedChips()
            }
            assertEquals(expected, seen, "$design selects its own preset values")
        }
    }

    @Test
    fun noTabOffersADefaultChipOrSwatchAndBackgroundSelectsThePresetPattern() {
        // A plain preset has no tile to select; the Plain chip says so instead.
        val presetBackground = mapOf(
            CardDesign.BOARD to "Circles", CardDesign.COLLAGE to "Speckle",
            CardDesign.POSTER to null, CardDesign.DOSSIER to null, CardDesign.LINKS to null,
        )
        val presetAccent = mapOf(
            CardDesign.BOARD to "#4FD1C5", CardDesign.COLLAGE to "#B4553A", CardDesign.POSTER to "#F4F0EA",
            CardDesign.DOSSIER to "#7FD4E8", CardDesign.LINKS to "#1A66D6",
        )
        for ((design, label) in presetBackground) panel(design) {
            val tabs = tabNames()
            assertTrue(tabs.isNotEmpty())
            for (tab in tabs) {
                pickTab(tab)
                onAllNodesWithText("Default").assertCountEquals(0)
                onAllNodesWithContentDescription("Default").assertCountEquals(0)
                if (tab == "Background pattern") {
                    val selected = onAllNodes(isSelectedRadio).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }
                    assertEquals(listOfNotNull(label), selected, "$design selects its preset background")
                    val plainOn = onAllNodes(isToggle and hasText("Plain")).fetchSemanticsNodes().single().config.getOrNull(SemanticsProperties.ToggleableState)
                    assertEquals(if (label == null) ToggleableState.On else ToggleableState.Off, plainOn, "$design Plain chip")
                }
                if (tab == "Accent colour") {
                    val selected = onAllNodes(isSelectedRadio).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }
                    assertEquals(1, selected.size, "$design accent selection")
                    assertTrue(selected.single().contains(presetAccent.getValue(design)), "$design selects its preset accent: $selected")
                }
            }
        }
    }

    private val isSelectedRadio = SemanticsMatcher("is a selected radio") {
        it.config.getOrNull(SemanticsProperties.Selected) == true && it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton &&
            it.config.getOrNull(SemanticsProperties.ContentDescription) != null
    }

    @Test
    fun everyPortraitShapeDrawsAGlyphThatDiffersFromTheOthers() {
        panel(CardDesign.BOARD) {
            pickTab("Photo size")
            val shapes = listOf("Circle", "Square", "Rounded", "Ellipse")
            val pixels = shapes.associateWith { name ->
                val image = onNodeWithContentDescription(name).captureToImage().toAwtImage()
                outDir?.let { ImageIO.write(image, "png", File(it, "k16-portrait-shape-${name.lowercase()}.png")) }
                image.pixelHash()
            }
            outDir?.let { ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(it, "k16-portrait-row.png")) }
            for (a in shapes) for (b in shapes) if (a < b) assertNotEquals(pixels.getValue(a), pixels.getValue(b), "$a and $b render the same glyph")
            assertTrue(pixels.values.toSet().size == shapes.size)
        }
    }

    // The glyph's silhouette: the pixels of the centre colour inside a 40px square at the chip's middle.
    private fun BufferedImage.pixelHash(): List<Int> {
        val cx = width / 2
        val cy = height / 2
        val ink = getRGB(cx, cy)
        return (cy - 20 until cy + 20).flatMap { y -> (cx - 20 until cx + 20).map { x -> if (getRGB(x, y) == ink) 1 else 0 } }
    }

    private val isRadio = SemanticsMatcher("is a radio") { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }

    @Test
    fun designTabsRunPalettePortraitBackgroundStyleAndNoneIsCalledPresets() {
        panel(CardDesign.BOARD) {
            val first = onAllNodes(isTab).fetchSemanticsNodes().take(2).map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }
            assertEquals(listOf(LAYOUT_TAB, THEMES_TAB), first)
            val tabs = tabNames()
            assertEquals(listOf("Ready-made styles", "Photo size", "Background pattern", "Content style"), tabs.take(4))
            assertTrue(tabs.none { it.contains("Presets", ignoreCase = true) })
        }
    }

    @Test
    fun shuffleLeadsTheThemesRowAndTheLayoutAndThemesToolsMarkWhatIsInUse() {
        val picked = mutableListOf<String>()
        var shuffles = 0
        val orchard = CARD_THEMES.first { it.id == "orchard" }
        val themed = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides.EMPTY.withTheme(orchard, CardDesign.LINKS))
        panel(CardDesign.LINKS, uiState = themed, onTheme = { picked += it.id }, onShuffle = { shuffles++ }) {
            pickTab(LAYOUT_TAB)
            assertEquals(listOf("Simple"), selectedPresets())
            onAllNodesWithText("Shuffle").assertCountEquals(0)
            pickTab(THEMES_TAB)
            assertEquals(listOf("Orchard"), selectedPresets())
            onNodeWithText("Shuffle").performSemanticsAction(SemanticsActions.OnClick)
            onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("clay")
            onNodeWithText("Clay").performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(1, shuffles)
            assertEquals(listOf("clay"), picked)
        }
    }

    @Test
    fun afterAShuffleNoThemeIsMarkedAndTheLayoutStillIs() {
        val orchard = CARD_THEMES.first { it.id == "orchard" }
        val rolled = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides.EMPTY.withTheme(orchard, CardDesign.LINKS), shuffled = true)
        panel(CardDesign.LINKS, uiState = rolled) {
            pickTab(LAYOUT_TAB)
            assertEquals(listOf("Simple"), selectedPresets())
            pickTab(THEMES_TAB)
            assertTrue(selectedPresets().isEmpty())
            onNodeWithText("Shuffle").assertIsNotSelected()
        }
    }

    @Test
    fun backgroundOffersOnlyWhatTheWebOverrideListAcceptsBesideThePreset() {
        val web = setOf("none", "soft-dots", "halftone-camo", "bold-blobs", "circles", "blobs", "dots", "waves", "lines", "rings", "grid", "checker", "zigzag", "confetti", "contours", "halftone", "sparkles", "gradient", "photo", "wallpaper")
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
                pickTab("Background pattern")
                onNodeWithContentDescription(presetLabel).performClick()
                onNodeWithContentDescription(other).performClick()
                assertEquals(listOf(CardOption.BACKGROUND to null, CardOption.BACKGROUND to otherId), calls, design)
            }
        }
    }

    @Test
    fun accentSwatchesSendNullForThePresetAndTheHexOtherwise() {
        for ((design, preset) in listOf(CardDesign.BOARD to "#4FD1C5", CardDesign.COLLAGE to "#B4553A")) {
            val calls = mutableListOf<Pair<CardOption, String?>>()
            panel(design, onOption = { o, v -> calls += o to v }) {
                pickTab("Accent colour")
                val descriptions = onAllNodes(isRadio).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }
                val presetDesc = descriptions.single { it.contains(preset, ignoreCase = true) }
                val otherDesc = descriptions.first { it != presetDesc }
                onNodeWithContentDescription(presetDesc).performClick()
                onNodeWithContentDescription(otherDesc).performClick()
                val hex = Regex("#[0-9A-Fa-f]{6}").find(otherDesc)!!.value
                assertEquals(listOf(CardOption.ACCENT to null, CardOption.ACCENT to hex), calls, design)
            }
        }
    }

    private val isToggle = SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)

    @Test
    fun thePresetsValueIsTheFirstChipInEveryRowAndIsSelectedWithNoOverrides() {
        for (design in presetChips.keys) panel(design) {
            var rows = 0
            for (tab in tabNames()) {
                pickTab(tab)
                val chips = onAllNodes(isToggle).fetchSemanticsNodes()
                if (chips.isEmpty()) continue
                rows++
                var states = chips.map { it.config.getOrNull(SemanticsProperties.ToggleableState) }
                if (tab == "Photo size" && CardOption.HEADER_LAYOUT in CardDesignSpecs.of(design)!!.options) {
                    assertEquals(listOf(ToggleableState.On, ToggleableState.Off, ToggleableState.Off), states.take(3), "$design/$tab: classic is not the one selected layout")
                    states = states.drop(3)
                }
                if (tab == "Photo size") {
                    assertEquals(listOf(ToggleableState.Off, ToggleableState.On, ToggleableState.Off), states.take(3), "$design/$tab: medium is not the one selected size")
                    assertEquals(ToggleableState.On, states[3], "$design/$tab: the shape row's first chip is not selected")
                    continue
                }
                // Solid is what an unset fill draws, so it starts selected; corners and shadow, now tiles, the web draws per style and start with none.
                if (tab == "Content style" && states.size > CardDesignSpecs.PRESENTATIONS.size) {
                    val rowSizes = listOf(CardDesignSpecs.PRESENTATIONS.size, CardDesignSpecs.BUTTON_FILLS.size)
                    var start = 0
                    rowSizes.forEachIndexed { row, size ->
                        val rowStates = states.subList(start, start + size)
                        assertEquals(1, rowStates.count { it == ToggleableState.On }, "$design/$tab group $row: selected chips")
                        assertEquals(ToggleableState.On, rowStates.first(), "$design/$tab: first chip is not the selected one")
                        start += size
                    }
                    assertEquals(start, states.size, "$design/$tab: unexpected chips")
                    val tiles = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).fetchSemanticsNodes()
                    assertEquals(CardDesignSpecs.BUTTON_CORNERS.size + CardDesignSpecs.BUTTON_SHADOWS.size, tiles.size, "$design/$tab: corner and shadow tiles")
                    assertTrue(tiles.none { it.config.getOrNull(SemanticsProperties.Selected) == true }, "$design/$tab: corners and shadow start with none")
                    continue
                }
                // The category chips run Plain, Pattern, Gradient, Image; the preset's own category is the marked one.
                if (tab == "Background pattern") {
                    val on = chips.filter { it.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On }
                        .map { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { t -> t.text } ?: "" }
                    assertEquals(listOf(if (CardBackgrounds.presetFor(design) == CardBackgrounds.NONE) "Plain" else "Pattern"), on, "$design/$tab: the preset's category is not the one marked")
                    continue
                }
                assertEquals(ToggleableState.On, states.first(), "$design/$tab: first chip is not the selected one")
                assertEquals(1, states.count { it == ToggleableState.On }, "$design/$tab: exactly one chip is selected")
            }
            assertTrue(rows >= 3, "$design checked only $rows segmented rows")
        }
    }

    @Test
    fun solidStandsForAnUnsetFillSoItSendsNull() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        val glass = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides(buttons = CardButtons(fill = "glass")))
        panel(CardDesign.LINKS, onOption = { o, v -> calls += o to v }, uiState = glass) {
            pickTab("Content style")
            onNodeWithText("Solid").performClick()
            onNodeWithText("Outline").performClick()
            assertEquals(listOf(CardOption.BUTTON_FILL to null, CardOption.BUTTON_FILL to "outline"), calls)
        }
    }

    @Test
    fun aPickedPatternShowsTheStrengthSliderAndThePresetDoesNot() {
        panel(CardDesign.BOARD, uiState = state(CardDesign.BOARD).copy(previewOverrides = CardOverrides(background = "dots"))) {
            pickTab("Background pattern")
            onNodeWithContentDescription("Strength").assertExists()
        }
        panel(CardDesign.BOARD) {
            pickTab("Background pattern")
            onAllNodesWithContentDescription("Strength").assertCountEquals(0)
        }
    }

    @Test
    fun aPickedPatternOffersItsColourBesideTheBackgroundColour() {
        panel(CardDesign.BOARD, uiState = state(CardDesign.BOARD).copy(previewOverrides = CardOverrides(background = "dots", backdrop = CardBackdrop(colour = "#3D5AFE")))) {
            pickTab("Background pattern")
            onNodeWithText("Pattern colour").assertExists()
            onNodeWithText("#3D5AFE").assertExists()
            onNodeWithText("Background colour").assertExists()
        }
    }

    @Test
    fun pickingThePresetValueSendsNullAndAnotherSendsItsId() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        panel(CardDesign.COLLAGE, onOption = { o, v -> calls += o to v }) {
            pickTab("Photo size")
            onNodeWithContentDescription("Circle").performClick()
            onNodeWithContentDescription("Square").performClick()
            assertEquals(listOf(CardOption.PORTRAIT_SHAPE to "circle", CardOption.PORTRAIT_SHAPE to null), calls)
        }
    }

    @Test
    fun photoSizeIsThreeChoicesAndMediumSendsNull() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        panel(CardDesign.LINKS, onOption = { o, v -> calls += o to v }) {
            pickTab("Photo size")
            onNodeWithText("Small").performClick()
            onNodeWithText("Large").performClick()
            onNodeWithText("Medium").performClick()
            assertEquals(listOf(CardOption.PORTRAIT_SIZE to "small", CardOption.PORTRAIT_SIZE to "large", CardOption.PORTRAIT_SIZE to null), calls)
        }
    }

    @Test
    fun aHeroOffersTheCoverAndDropsThePortraitRows() {
        val calls = mutableListOf<Pair<CardOption, String?>>()
        val cover = HomebaseImageData(driveId = SystemDriveConstants.homePageConfigDrive.alias, fileId = Uuid.random(), payloadKey = "hdr", isEncrypted = false, lastModified = null, keyHeader = KeyHeader.empty())
        val hero = state(CardDesign.LINKS).copy(headerImage = cover, previewOverrides = CardOverrides(header = CardHeader(CardHeaders.HERO)))
        panel(CardDesign.LINKS, onOption = { o, v -> calls += o to v }, uiState = hero) {
            pickTab("Photo size")
            assertTrue(onAllNodesWithText("Small").fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithContentDescription("Square").fetchSemanticsNodes().isEmpty())
            onNodeWithText("Home page cover").performClick()
            assertEquals(listOf<Pair<CardOption, String?>>(CardOption.HEADER_SOURCE to CardHeaders.COVER), calls)
        }
    }

    @Test
    fun noCoverMeansNoHeaderPhotoRow() {
        val banner = state(CardDesign.LINKS).copy(previewOverrides = CardOverrides(header = CardHeader("banner")))
        panel(CardDesign.LINKS, uiState = banner) {
            pickTab("Photo size")
            assertTrue(onAllNodesWithText("Home page cover").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun aDesignWithoutAPortraitOffersNoPhotoSize() {
        panel(CardDesign.POSTER) { assertTrue("Photo size" !in tabNames()) }
    }
}
