package id.homebase.core.ui.screens.vault.gallery

import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

@OptIn(ExperimentalTestApi::class)
class VaultGalleryDetailSheetFieldsTest {
    private val store = LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob()))
    private val labels = mutableListOf<String?>()
    private val notes = mutableListOf<String?>()

    private fun ComposeUiTest.show(label: String?, note: String?) = setContent {
        val file = remember {
            VaultEntry(
                fileId = Uuid.random(),
                uniqueId = Uuid.random(),
                driveId = Uuid.random(),
                fileName = "receipt.txt",
                label = label,
                contentType = "text/plain",
                sizeBytes = 0L,
                createdAt = 0L,
                previewThumbnail = null,
                keyHeader = KeyHeader.empty(),
                isEncrypted = true,
                versionTag = null,
                payloadDescriptors = listOf(PayloadDescriptor(key = "vlt_pg_00", contentType = "text/plain")),
                notes = note,
            )
        }
        HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
            Surface {
                VaultGalleryDetailSheet(
                    file = file,
                    pages = file.payloadDescriptors,
                    pagerState = rememberPagerState { 1 },
                    labelState = remember { TextFieldState(label ?: "") },
                    onAppendPages = {},
                    onUpdateLabel = { labels += it },
                    onUpdateNotes = { notes += it },
                    onEditPage = { _, _ -> },
                    localAttachmentStore = store,
                )
            }
        }
    }

    private fun ComposeUiTest.labelField(): SemanticsNodeInteraction = onAllNodes(hasSetTextAction())[0]
    private fun ComposeUiTest.notesField(): SemanticsNodeInteraction = onAllNodes(hasSetTextAction())[1]

    @Test
    fun aTypedLabelSavesOnDone() = runDesktopComposeUiTest(411, 820) {
        show(label = null, note = null)
        labelField().performTextInput("Tax 2026")
        labelField().performImeAction()
        waitForIdle()
        assertEquals(listOf<String?>("Tax 2026"), labels)
    }

    @Test
    fun doneOnAnUnchangedLabelSavesNothing() = runDesktopComposeUiTest(411, 820) {
        show(label = "Tax", note = null)
        labelField().performClick()
        labelField().performImeAction()
        waitForIdle()
        assertEquals(emptyList(), labels)
    }

    @Test
    fun aClearedLabelSavesAsNone() = runDesktopComposeUiTest(411, 820) {
        show(label = "Tax", note = null)
        labelField().performTextClearance()
        labelField().performImeAction()
        waitForIdle()
        assertEquals(listOf<String?>(null), labels)
    }

    @Test
    fun typedNotesSaveWhenFocusLeaves() = runDesktopComposeUiTest(411, 820) {
        show(label = null, note = null)
        notesField().performTextInput("Paid in cash")
        labelField().performClick()
        waitForIdle()
        assertEquals(listOf<String?>("Paid in cash"), notes)
    }
}
