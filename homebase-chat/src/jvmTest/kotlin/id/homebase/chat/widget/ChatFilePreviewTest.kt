package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.chat.widget.preview.PreviewFile
import id.homebase.core.ui.SystemBars
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class ChatFilePreviewTest {

    private fun tempFile(suffix: String, content: String) =
        File.createTempFile("viewer", suffix).apply { deleteOnExit(); writeText(content) }

    private fun pdf(pages: Int): File = tempFile(".pdf", blankPdf(pages))

    private fun viewer(vararg files: PreviewFile, opened: String = files.first().payloadKey, failed: Set<String> = emptySet()) =
        FullScreenOverlay.FilePreviewData(Uuid.random(), Uuid.random(), files.toList(), opened, Instant.fromEpochSeconds(0), failed)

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
                    ChatFilePreview(viewer(PreviewFile("a", "a.pdf", FilePreviewKind.Pdf)), { file.path }, { false }, {}, {}, this)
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
                ChatFilePreview(viewer(PreviewFile("a", "a.txt", FilePreviewKind.Text)), { file.path }, { false }, {}, {}, null)
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("readable").fetchSemanticsNodes().isNotEmpty() }

        tapToggle()
        assertTrue(SystemBars.hidden.value)
        assertEquals(surface, edgeColor())
    }

    private val threeTexts = arrayOf("a", "b", "c").map { PreviewFile(it, "$it.txt", FilePreviewKind.Text) }.toTypedArray()

    @Test
    fun aMessagesFilesArePagedFromTheOneTappedAndFetchedOnlyWhenReached() = runComposeUiTest {
        val paths = threeTexts.associate { it.payloadKey to tempFile(".txt", "body of ${it.name}").path }
        val reached = mutableStateListOf<String>()
        val downloaded = mutableListOf<String>()
        setContent {
            HomebaseTheme {
                ChatFilePreview(
                    viewer(*threeTexts, opened = "b"), { key -> paths[key].takeIf { key in reached } }, { false }, { downloaded += it }, {}, null,
                    onReached = { reached += it },
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("body of b.txt").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("b.txt").assertExists()
        onNodeWithText("2 of 3", substring = true).assertExists()
        assertEquals(listOf("b"), reached.toList())

        onRoot().performTouchInput { swipeLeft() }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("body of c.txt").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("c.txt").assertExists()
        onNodeWithText("3 of 3", substring = true).assertExists()
        assertEquals(listOf("b", "c"), reached.toList())
        onNodeWithContentDescription("Download file").performClick()
        assertEquals(listOf("c"), downloaded)

        onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        onNodeWithText("2 of 3", substring = true).assertExists()
        onNodeWithContentDescription("Previous item").performClick()
        waitForIdle()
        onNodeWithText("1 of 3", substring = true).assertExists()
        assertEquals(0, onAllNodesWithContentDescription("Previous item").fetchSemanticsNodes().size)
    }

    @Test
    fun aFileThatFailedShowsSoAndDoesNotStopTheSwipe() = runComposeUiTest {
        val path = tempFile(".txt", "readable").path
        val reached = mutableListOf<String>()
        setContent {
            HomebaseTheme {
                ChatFilePreview(
                    viewer(*threeTexts, opened = "a", failed = setOf("b")), { key -> path.takeIf { key != "b" } }, { false }, {}, {}, null,
                    onReached = { reached += it },
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("readable").fetchSemanticsNodes().isNotEmpty() }
        tapToggle()
        assertTrue(SystemBars.hidden.value)

        onRoot().performTouchInput { swipeLeft() }
        waitForIdle()
        onNodeWithText("Couldn't load this file.").assertExists()
        onNodeWithText("Try again").performClick()
        assertEquals(listOf("a", "b", "b"), reached)
        onNodeWithText("2 of 3", substring = true).assertExists()
        assertFalse(SystemBars.hidden.value, "a page with nothing to tap needs its bar")

        onRoot().performTouchInput { swipeLeft() }
        waitForIdle()
        onNodeWithText("3 of 3", substring = true).assertExists()
    }

    @Test
    fun aLoneFileHasNoPositionAndNoArrows() = runComposeUiTest {
        val path = tempFile(".txt", "readable").path
        setContent { HomebaseTheme { ChatFilePreview(viewer(threeTexts[0]), { path }, { false }, {}, {}, null) } }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("readable").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, onAllNodesWithText("1 of 1", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithContentDescription("Next item").fetchSemanticsNodes().size)
    }
}

internal fun blankPdf(pages: Int): String {
    val ids = List(pages) { it + 3 }
    return buildString {
        append("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        append("2 0 obj\n<< /Type /Pages /Count $pages /Kids [${ids.joinToString(" ") { "$it 0 R" }}] >>\nendobj\n")
        ids.forEach { append("$it 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] >>\nendobj\n") }
        append("trailer\n<< /Root 1 0 R /Size ${pages + 3} >>\n%%EOF\n")
    }
}
