package id.homebase.core.ui.screens.card

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ProfileCardStyleRowTest {

    private val outDir: File? = System.getenv("CARD_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }

    private val labels = mapOf(
        CardDesign.POSTER to listOf("Espresso", "Midnight", "Wine", "Pine", "Cobalt", "Rust", "Slate", "Plum"),
        CardDesign.BOARD to listOf("Ocean", "Forest", "Plum", "Terracotta", "Charcoal", "Sky", "Butter", "Blush", "Purple"),
        CardDesign.COLLAGE to listOf("Linen", "Sage", "Mist", "Rose", "Lilac", "Kraft", "Night", "Mono", "Blue", "Slate", "Ink"),
        CardDesign.DOSSIER to listOf("Onyx", "Ink", "Moss", "Oxblood", "Graphite", "Paper", "Blueprint", "Sand", "Plum", "Mist"),
        CardDesign.LINKS to listOf("Frost", "Slate", "Mint", "Peach", "Lavender", "Navy", "Lemon", "Blue", "Cobalt", "Plum"),
        CardDesign.BENTO to listOf("Bento", "Amber"),
        CardDesign.COVER to listOf("Cover", "Evening"),
        CardDesign.PASS to listOf("Boarding pass", "Red-eye"),
        CardDesign.TABS to listOf("Folder tabs", "Archive"),
        CardDesign.SPINE to listOf("Spine", "Ember"),
        CardDesign.MONO to listOf("Monogram", "Noir"),
    )

    private fun row(design: String, fontScale: Float, dark: Boolean, check: (still: Boolean) -> Unit) =
        runDesktopComposeUiTest(width = 360, height = 200) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                        CardStyleRow(cardStylesFor(design), CardOverrides(), design, enabled = true, onStyle = {}, custom = null, onCustom = {})
                    }
                }
            }
            waitForIdle()
            val still = onAllNodes(hasScrollAction()).fetchSemanticsNodes().isEmpty()
            labels.getValue(design).forEachIndexed { index, label ->
                // The strip is lazy, so a later tile is only there once scrolled to; Custom leads, then the design's own sets,
                // which come before any other design's set of the same name.
                if (!still) onNode(hasScrollAction()).performScrollToIndex(index + 1)
                val node = onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().first()
                assertTrue(node.size.width > 0, "$design x$fontScale: $label has no width")
                val tile = generateSequence(node.parent) { it.parent }.first { it.config.contains(SemanticsProperties.Role) || it.config.contains(SemanticsProperties.Selected) }
                // A name may take most of the gap beside its tile, and no more.
                assertTrue(node.size.width <= tile.size.width + 8, "$design x$fontScale: $label is wider than its tile and its gap")
                if (still) assertTrue(node.boundsInRoot.left >= 0f && node.boundsInRoot.right <= 360f, "$design x$fontScale: $label ${node.boundsInRoot} leaves the row")
            }
            outDir?.let { ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File(it, "style-row-$design-x$fontScale-${if (dark) "dark" else "light"}.png")) }
            check(still)
        }

    // The design's own sets lead, then every other design's that reads on it, so the row scrolls rather than squeezing a name.
    @Test
    fun everyDesignsTilesAreDefaultThenItsSchemesInOneScrollingRowAt360dp() {
        for (design in CardDesign.all) for (dark in listOf(false, true)) {
            assertTrue(cardStylesFor(design).size >= labels.getValue(design).size, design)
            row(design, 1f, dark) { still -> assertTrue(!still, "$design should scroll at 360dp") }
        }
    }

    @Test
    fun atLargeTextNoNameIsCut() {
        for (design in CardDesign.all) for (dark in listOf(false, true)) row(design, 1.6f, dark) {}
    }
}
