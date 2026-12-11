package id.homebase.chat.viewonce

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.widget.MediaAttachmentEditor
import org.koin.compose.KoinIsolatedContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.dp
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.chat.widget.MessageTextFieldForAttachment
import id.homebase.chat.widget.VIEW_ONCE_TOGGLE_TAG
import id.homebase.chat.widget.attachmentEditorKoin
import id.homebase.chat.widget.testPhoto
import id.homebase.chat.widget.ViewOnceToggle
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class ViewOnceAddMoreTest {

    private val koin = attachmentEditorKoin()

    private val photo = testPhoto()

    private fun addButtonsEnabled(addMoreEnabled: Boolean): List<Boolean> {
        val enabled = mutableListOf<Boolean>()
        runDesktopComposeUiTest {
            setContent {
                KoinIsolatedContext(koin) {
                    MaterialTheme {
                        MediaAttachmentEditor(
                            attachments = listOf(AttachmentPendingFile.FileImage(id = Uuid.random(), file = photo)),
                            currentPage = 0,
                            onPageChanged = {},
                            onAddImage = {},
                            onCameraClick = {},
                            onRemoveFile = {},
                            addMoreEnabled = addMoreEnabled,
                        )
                    }
                }
            }
            waitForIdle()
            val nodes = onAllNodes(hasContentDescription("Add image")).fetchSemanticsNodes()
            nodes.forEach { enabled += !it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) }
        }
        return enabled
    }

    @Test
    fun whileTheToggleIsOnBothAddMoreButtonsAreDisabled() {
        val states = addButtonsEnabled(addMoreEnabled = false)
        assertEquals(2, states.size, "the camera and the + both add another item")
        assertEquals(listOf(false, false), states)
    }

    @Test
    fun withTheToggleOffBothAddMoreButtonsWork() {
        assertEquals(listOf(true, true), addButtonsEnabled(addMoreEnabled = true))
    }

    @Test
    fun theCaptionBarToggleIsAFullTouchTargetInBothStates() {
        for (checked in listOf(false, true)) runDesktopComposeUiTest {
            setContent {
                KoinIsolatedContext(koin) {
                    MaterialTheme {
                        MessageTextFieldForAttachment(
                            state = rememberRichTextState(),
                            onSendMessage = {},
                            viewOnceToggle = ViewOnceToggle(checked) {},
                            showFormattingToolbar = false,
                        )
                    }
                }
            }
            waitForIdle()
            val bounds = onNodeWithTag(VIEW_ONCE_TOGGLE_TAG).getBoundsInRoot()
            assertTrue(bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp, "checked=$checked: $bounds")
        }
    }
}
