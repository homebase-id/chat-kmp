package id.homebase.core.ui.screens.card

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * The design editor at phone, tablet and desktop widths, each category open, light and dark, English and Danish at a large font.
 * Set CARD_PANE_SHOTS_DIR to write the images; without it the states are only composed.
 */
@OptIn(ExperimentalTestApi::class)
class CardEditorPaneShotsTest {

    private val outDir: File? = System.getenv("CARD_PANE_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }

    private val public = ProfileCard(id = Uuid.random(), versionTag = Uuid.random(), audience = CardAudience.Public, design = CardDesign.LINKS)
    private val poolside = CARD_THEMES.first { it.id == "poolside" }
    private val state = ProfileCardUiState(
        isCardReady = true,
        cards = listOf(public),
        previewDesign = poolside.design,
        previewOverrides = CardOverrides().withTheme(poolside),
    )

    private val sizes = listOf("360" to (360 to 740), "393" to (393 to 800), "820" to (820 to 1180), "1280" to (1280 to 820))

    @Test
    fun everyCategoryRendersAtEveryWidth() {
        val original = Locale.getDefault()
        try {
            for ((size, dims) in sizes) {
                for (category in CATEGORIES) {
                    for (dark in listOf(false, true)) shot("$size-$category-${if (dark) "dark" else "light"}", dims, dark, 1f, category)
                }
            }
            for (language in listOf("en", "da")) {
                Locale.setDefault(Locale.forLanguageTag(language))
                for ((size, dims) in sizes) {
                    for (category in CATEGORIES) shot("$size-$category-$language-1.3", dims, dark = false, fontScale = 1.3f, category = category)
                }
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun tweakedThemeAndEachBackgroundStyleRender() {
        val edited = state.copy(previewOverrides = state.overrides.with(CardOption.BUTTON_SHADOW, "hard"), startTheme = poolside.id)
        val extras = listOf(
            Triple("theme-edited", edited, "theme"),
            Triple("background-plain", state.copy(previewOverrides = CardOverrides()), "background"),
            Triple("background-pattern", state.copy(previewOverrides = CardOverrides(background = "dots")), "background"),
            Triple(
                "background-gradient",
                state.copy(previewOverrides = CardOverrides().withBackdrop(CardBackgrounds.GRADIENT, CardBackdrop(from = "#FBD3C4", to = "#F6B6CF", direction = "down"))),
                "background",
            ),
            Triple("background-no-gradient", state.copy(previewOverrides = CardOverrides(palette = CardPalette(ink = "#8A8A8A", accent = "#8A8A8A"))), "background"),
        )
        for ((name, extra, category) in extras) {
            for ((size, dims) in sizes.filter { it.first in setOf("393", "1280") }) shot("$size-$name", dims, dark = false, fontScale = 1f, category = category, start = extra)
        }
    }

    private fun shot(name: String, dims: Pair<Int, Int>, dark: Boolean, fontScale: Float, category: String, start: ProfileCardUiState = state) =
        runDesktopComposeUiTest(width = (dims.first * SCALE).toInt(), height = (dims.second * SCALE).toInt()) {
            mainClock.autoAdvance = false
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(SCALE, fontScale)) {
                    HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                        CardExpressiveTheme {
                            var uiState by remember { mutableStateOf(start) }
                            ProfileCardEditorContent(
                                uiState = uiState,
                                onBack = {},
                                onSelect = {},
                                onOption = { option, value -> uiState = uiState.copy(previewOverrides = uiState.overrides.with(option, value)) },
                                onBlockOrder = {},
                                onSave = {},
                                onTheme = { uiState = uiState.copy(previewDesign = it.design, previewOverrides = uiState.overrides.withTheme(it)) },
                                snackbarHostState = remember { SnackbarHostState() },
                            ) { Box(Modifier.fillMaxSize().background(Color(hexToArgb(uiState.overrides.pickedColours(uiState.design).ground!!)))) }
                        }
                    }
                }
            }
            mainClock.advanceTimeBy(SETTLE_MS)
            open(category)
            mainClock.advanceTimeBy(SETTLE_MS)
            val image = onAllNodes(isRoot()).onFirst().captureToImage()
            assertTrue(image.width > 0)
            outDir?.let { ImageIO.write(image.toAwtImage(), "png", File(it, "$name.png")) }
        }

    private fun ComposeUiTest.open(category: String) {
        onNodeWithTag("card_category_$category").performSemanticsAction(SemanticsActions.OnClick)
    }

    private companion object {
        const val SCALE = 2f
        const val SETTLE_MS = 1_500L
        val CATEGORIES = listOf("theme", "layout", "colours", "background", "buttons", "text")
    }
}
