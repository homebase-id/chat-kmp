package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.conversationlist.DecryptedFileKey
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class DocumentGalleryTest {

    private val koin = koinApplication {
        modules(module {
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
        })
    }

    private val pixels = ThumbnailDescriptor(pixelWidth = 600, pixelHeight = 800, contentType = "image/webp", content = Base64Bytes(ByteArray(0)))

    private fun file(i: Int, type: String = "application/pdf", hasPage: Boolean = true) = PayloadDescriptor(
        key = "file$i", contentType = type, iv = Base64Bytes(ByteArray(16)), descriptorContent = "Quarterly plan $i.pdf",
        bytesWritten = 1024L * i, previewThumbnail = pixels.takeIf { hasPage },
    )

    private fun photo(i: Int) = PayloadDescriptor(key = "photo$i", contentType = "image/jpeg", iv = Base64Bytes(ByteArray(16)), previewThumbnail = pixels)

    private var tapped: String? = null
    private var pressed: String? = null
    private var rightClicked: String? = null
    private val fileId = Uuid.random()

    /** The bubble's media on a 360 dp phone. */
    private fun ComposeUiTest.show(payloads: List<PayloadDescriptor>, decryptedFiles: Map<DecryptedFileKey, String> = emptyMap()) = setContent {
        KoinIsolatedContext(koin) {
            HomebaseTheme(darkTheme = false) {
                Box(Modifier.width(312.dp)) {
                    MediaMessage(
                        payloads = payloads, decryptedFiles = decryptedFiles.toPersistentMap(), fileId = fileId, driveId = Uuid.random(),
                        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
                        onMediaClick = { tapped = it.key }, onMediaLongPress = { payload, _ -> pressed = payload.key }, onMediaSecondaryPress = { rightClicked = it.key },
                        sharedTransitionScope = null, animatedVisibilityScope = null, messageId = Uuid.random(), downloadingFiles = emptySet(),
                    )
                }
            }
        }
    }

    private fun ComposeUiTest.bounds(name: String) = onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun ComposeUiTest.isCut(name: String): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layouts)
        return layouts.single().let { it.isLineEllipsized(it.lineCount - 1) }
    }

    @Test
    fun everyShownDocumentHasItsWholeNameAndSizeAndOpensItself() {
        for (count in 2..4) for (hasPage in listOf(true, false)) runComposeUiTest {
            show((1..count).map { file(it, hasPage = hasPage) })
            for (i in 1..count) {
                assertFalse(isCut("Quarterly plan $i.pdf"), "$count documents, page=$hasPage: name $i is cut")
                onNodeWithText("$i KB", useUnmergedTree = true).assertExists()
                onNodeWithText("Quarterly plan $i.pdf").performClick()
                assertEquals("file$i", tapped)
                onNodeWithText("Quarterly plan $i.pdf").performTouchInput { longClick() }
                assertEquals("file$i", pressed)
            }
            onAllNodesWithTag(MORE_DOCUMENTS_TAG).assertCountEquals(0)
        }
    }

    @Test
    fun moreOpensTheFirstHiddenDocumentAndTheFourthStaysReachable() {
        for (hasPage in listOf(true, false)) runComposeUiTest {
            show((1..9).map { file(it, hasPage = hasPage) })
            onNodeWithText("+5").performClick()
            assertEquals("file5", tapped)
            onNodeWithText("Quarterly plan 4.pdf", useUnmergedTree = true).performClick()
            assertEquals("file4", tapped)
            onAllNodesWithText("Quarterly plan 5.pdf").assertCountEquals(0)
        }
    }

    @Test
    fun aFileTheViewerCannotShowIsNeverHidden() {
        val files = (1..4).map { file(it) } + file(5, "application/zip", hasPage = false) + file(6)
        val (shown, hidden) = files.splitDocuments()
        assertEquals(listOf("file1", "file2", "file3", "file4", "file5"), shown.map { it.key })
        assertEquals(listOf("file6"), hidden.map { it.key })
    }

    @Test
    fun aDocumentWithoutAPageTakesOneShortRow() = runComposeUiTest {
        show(listOf(file(1, hasPage = false), file(2), file(3)))
        assertEquals(bounds("Quarterly plan 2.pdf").top, bounds("Quarterly plan 3.pdf").top)
        assertTrue(bounds("Quarterly plan 1.pdf").top > bounds("Quarterly plan 2.pdf").bottom)
        assertTrue(onNodeWithText("Quarterly plan 1.pdf").getUnclippedBoundsInRoot().let { it.bottom - it.top } < 80.dp)
    }

    @Test
    fun photosStandAboveTheDocuments() = runComposeUiTest {
        show(listOf(file(1), photo(1), file(2), photo(2)))
        // Two photos side by side at half the bubble's width, then the first pages.
        assertTrue(bounds("Quarterly plan 1.pdf").top > 156.dp + 120.dp)
        onNodeWithTag(ChatBubbleTestTags.MEDIA).performTouchInput { click(Offset(width * 0.75f, 20f)) }
        assertEquals("photo2", tapped)
    }

    @Test
    fun aRightClickOnALonePhotoOrADocumentNamesIt() = runComposeUiTest {
        show(listOf(file(1), photo(1)))
        onNodeWithTag(ChatBubbleTestTags.MEDIA).performMouseInput { rightClick(Offset(width / 2f, 20f)) }
        assertEquals("photo1", rightClicked)
        onNodeWithText("Quarterly plan 1.pdf").performMouseInput { rightClick() }
        assertEquals("file1", rightClicked)
    }

    @Test
    fun aRightClickOnTheCountNamesTheDocumentItOpens() = runComposeUiTest {
        show((1..9).map { file(it) })
        onNodeWithTag(MORE_DOCUMENTS_TAG).performMouseInput { rightClick() }
        assertEquals("file5", rightClicked)
    }

    @Test
    fun aDrawnPageThatIsGoneFromTheCacheIsAFileRowAgain() = runComposeUiTest {
        show(
            listOf(file(1, hasPage = false), file(2)),
            mapOf(DecryptedFileKey(fileId, "file1", firstPage = true) to "/no/such/page.jpg"),
        )
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("File type icon", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        assertTrue(bounds("Quarterly plan 1.pdf").top > bounds("Quarterly plan 2.pdf").bottom)
    }
}
