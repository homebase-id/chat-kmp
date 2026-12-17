package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.chat.conversationlist.AttachmentPendingFile
import org.koin.compose.KoinIsolatedContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MediaAttachmentEditorPageTest {

    private val koin = attachmentEditorKoin()

    private val photo = testPhoto()

    private fun image() = AttachmentPendingFile.FileImage(id = Uuid.random(), file = photo)

    @Test
    fun addingAndRemovingAttachmentsKeepsThePagerOnTheRightPage() = runDesktopComposeUiTest {
        val a = image()
        val b = image()
        val c = image()
        val labels = mapOf(a.attachmentId to "Page A", b.attachmentId to "Page B", c.attachmentId to "Page C")
        var attachments by mutableStateOf(listOf<AttachmentPendingFile>(a, b))
        var page by mutableStateOf(1)
        setContent {
            KoinIsolatedContext(koin) {
                MaterialTheme {
                    MediaAttachmentEditor(
                        attachments = attachments,
                        currentPage = page,
                        onPageChanged = { page = it },
                        imageOverlay = { Text(labels.getValue(it.attachmentId)) },
                    )
                }
            }
        }
        onNodeWithText("Page B").assertIsDisplayed()

        attachments = attachments + c
        waitForIdle()
        assertEquals(1, page)
        onNodeWithText("Page B").assertIsDisplayed()

        attachments = attachments - b
        waitForIdle()
        assertEquals(1, page)
        onNodeWithText("Page C").assertIsDisplayed()

        attachments = attachments - c
        waitForIdle()
        assertEquals(0, page)
        onNodeWithText("Page A").assertIsDisplayed()
    }
}
