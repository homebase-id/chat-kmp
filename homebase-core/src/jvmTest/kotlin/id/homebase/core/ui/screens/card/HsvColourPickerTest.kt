package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class HsvColourPickerTest {

    private val outDir: File? = System.getenv("CARD_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }

    private fun picker(start: String, store: (String) -> String = { it }, check: ComposeUiTest.(() -> String) -> Unit) = runDesktopComposeUiTest(800, 800) {
        var hex by mutableStateOf(start)
        setContent { HsvColourPicker(hex, enabled = true, onHex = { hex = store(it) }, modifier = Modifier.width(320.dp)) }
        check { hex }
    }

    @Test
    fun draggingTheSquareSetsSaturationAndBrightness() = picker("#1A66D6") { hex ->
        onNodeWithContentDescription("Saturation and brightness").performMouseInput {
            moveTo(center)
            press()
            moveTo(bottomRight)
            release()
        }
        waitForIdle()
        assertTrue(Hsv.of(hex()).value < 0.02f, "dragged to black, got ${hex()}")
    }

    @Test
    fun aHueSurvivesDraggingThroughBlack() = picker("#1A66D6") { hex ->
        val square = onNodeWithContentDescription("Saturation and brightness")
        square.performMouseInput { click(bottomLeft) }
        waitForIdle()
        assertEquals(0f, Hsv.of(hex()).saturation, "no hue left in ${hex()}")
        square.performMouseInput { click(topRight) }
        waitForIdle()
        val hue = Hsv.of(hex()).hue
        assertTrue(hue in 210f..220f, "kept the blue hue, got $hue")
    }

    @Test
    fun aHueSurvivesAGreyTheCardStoresDarker() = picker("#1A66D6", store = { if (Hsv.of(it).saturation == 0f) "#333333" else it }) { hex ->
        val square = onNodeWithContentDescription("Saturation and brightness")
        square.performMouseInput { click(topLeft) }
        waitForIdle()
        assertEquals("#333333", hex())
        square.performMouseInput { click(topRight) }
        waitForIdle()
        val hue = Hsv.of(hex()).hue
        assertTrue(hue in 210f..220f, "kept the blue hue, got $hue")
    }

    @Test
    fun theHueSliderTakesAnAccessibleValue() = picker("#1A66D6") { hex ->
        onNodeWithContentDescription("Hue").performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        waitForIdle()
        assertEquals(120f, Hsv.of(hex()).hue, 1f)
    }

    // CARD_SHOTS_DIR writes the picker as the phone sheet and the wide panel show it, and at 360dp in English and Danish at two font scales.
    @Test
    fun pickerRendersOnPhoneAndDesktopWidths() {
        for (dark in listOf(false, true)) {
            for ((name, widthDp) in listOf("phone" to 393, "panel" to 440)) shot("picker-$name-${if (dark) "dark" else "light"}", widthDp, dark, panel = name == "panel")
        }
        val original = Locale.getDefault()
        try {
            for (language in listOf("en", "da")) {
                Locale.setDefault(Locale.forLanguageTag(language))
                for (scale in listOf(1f, 1.3f)) shot("picker-360-$language-$scale", 360, dark = false, fontScale = scale)
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    private fun shot(name: String, widthDp: Int, dark: Boolean, panel: Boolean = false, fontScale: Float = 1f) =
        runDesktopComposeUiTest((widthDp * SCALE).toInt(), (1000 * SCALE).toInt()) {
            val start = CardOverrides(palette = CardPalette(ground = "#F5E6C8", ink = "#B8A07A", surface = "#3A2E1F", surfaceInk = "#F5E6C8"))
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(SCALE, fontScale)) {
                    HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) { CardExpressiveTheme {
                        var overrides by remember { mutableStateOf(start) }
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            CardColourPicker(
                                CardDesign.BOARD, overrides, enabled = true,
                                onColours = { overrides = overrides.withCustomColours(it, CardDesign.BOARD) },
                                onButtonColours = { overrides = overrides.withButtonColours(it, CardDesign.BOARD) },
                                onAccent = {},
                                onGradient = {},
                                onPattern = {},
                                onColourFix = {},
                                picking = ColourTarget.GROUND,
                                fromRows = panel,
                                onPick = {},
                                onClose = {},
                                modifier = Modifier.padding(start = 24.dp, end = 24.dp),
                            )
                        }
                    } }
                }
            }
            onNode(hasContentDescription("Saturation and brightness") or hasContentDescription("Mætning og lysstyrke"))
                .performMouseInput { click(Offset(width * 0.7f, height * 0.3f)) }
            waitForIdle()
            val image = onAllNodes(isRoot()).onFirst().captureToImage()
            outDir?.let { ImageIO.write(image.toAwtImage(), "png", File(it, "$name.png")) }
        }

    private companion object {
        const val SCALE = 2f
    }
}
