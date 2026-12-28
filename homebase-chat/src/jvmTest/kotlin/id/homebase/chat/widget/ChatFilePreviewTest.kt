package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.core.ui.SystemBars
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalTestApi::class)
class ChatFilePreviewTest {

    private fun tempFile(suffix: String, content: String) =
        File.createTempFile("viewer", suffix).apply { deleteOnExit(); writeText(content) }

    private fun pdf(pages: Int): File {
        val ids = List(pages) { it + 3 }
        return tempFile(".pdf", buildString {
            append("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Count $pages /Kids [${ids.joinToString(" ") { "$it 0 R" }}] >>\nendobj\n")
            ids.forEach { append("$it 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] >>\nendobj\n") }
            append("trailer\n<< /Root 1 0 R /Size ${pages + 3} >>\n%%EOF\n")
        })
    }

    private fun ComposeUiTest.firstPage(): Rect =
        onNodeWithContentDescription("PDF page 1 of 3").fetchSemanticsNode().boundsInRoot

    private fun ComposeUiTest.tapToggle() {
        onRoot().performTouchInput { click(Offset(centerX, centerY)) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    private fun ComposeUiTest.edgeColor(): Color = onRoot().captureToImage().toPixelMap()[2, 2]

    @Test
    fun aPdfGoesBlackUnderHiddenBarsWithoutMovingAndGivesTheBarsBack() = runComposeUiTest {
        val file = pdf(pages = 3)
        var open by mutableStateOf(true)
        setContent {
            HomebaseTheme(darkTheme = false) {
                AnimatedVisibility(open, exit = fadeOut(tween(1_000))) {
                    ChatFilePreview("a.pdf", FilePreviewKind.Pdf, Instant.fromEpochSeconds(0), file.path, false, {}, {}, this)
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("PDF page 1 of 3").fetchSemanticsNodes().isNotEmpty() }
        val barBottom = with(density) { 64.dp.toPx() }
        val shown = firstPage()
        assertTrue(shown.top >= barBottom, "page one starts at ${shown.top}, under the bar")

        tapToggle()
        assertTrue(SystemBars.hidden.value)
        assertEquals(Color.Black, edgeColor())
        assertEquals(shown, firstPage())

        onRoot().performTouchInput { swipeUp(startY = centerY + 100f, endY = centerY - 100f) }
        waitForIdle()
        val scrolled = firstPage()
        assertEquals(0f, scrolled.top, "the page is cut off below the top edge")

        tapToggle()
        assertFalse(SystemBars.hidden.value)
        assertEquals(scrolled, firstPage())

        tapToggle()
        assertTrue(SystemBars.hidden.value)
        mainClock.autoAdvance = false
        open = false
        mainClock.advanceTimeBy(100)
        assertFalse(SystemBars.hidden.value, "the bars wait for the viewer to finish fading")
        onNodeWithContentDescription("PDF page 1 of 3").assertExists()
    }

    @Test
    fun aTextFileKeepsTheThemeSurfaceWhileTheBarsAreHidden() = runComposeUiTest {
        val file = tempFile(".txt", "readable")
        var surface = Color.Unspecified
        setContent {
            HomebaseTheme(darkTheme = false) {
                surface = MaterialTheme.colorScheme.surface
                ChatFilePreview("a.txt", FilePreviewKind.Text, Instant.fromEpochSeconds(0), file.path, false, {}, {}, null)
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("readable").fetchSemanticsNodes().isNotEmpty() }

        tapToggle()
        assertTrue(SystemBars.hidden.value)
        assertEquals(surface, edgeColor())
    }
}
