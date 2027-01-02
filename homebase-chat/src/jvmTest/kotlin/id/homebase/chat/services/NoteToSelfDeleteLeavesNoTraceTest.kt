@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import id.homebase.chat.services.outbox.MutationOutcome
import id.homebase.api.client.drives.HomebaseFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid
import kotlin.uuid.ExperimentalUuidApi

class NoteToSelfDeleteLeavesNoTraceTest {

    @Test
    fun deletingAMessageInNoteToSelf_removesItFromTheOpenChat() = deletesANote()

    /** The window still holds it under the file id it had until our server gave it one. */
    @Test
    fun deletingANoteRightAfterItWasSent_removesItToo() = deletesANote { file ->
        commit(file.copy(fileId = Uuid.random(), fileMetadata = file.fileMetadata.copy(updated = file.fileMetadata.updated.addMilliseconds(1))))
    }

    private fun deletesANote(beforeTheDelete: suspend ChatMessageStreamTestFixture.(HomebaseFile) -> Unit = {}) = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        val noteToSelf = ChatProtocol.ConversationWithYourselfId
        val file = fixture.buildMessageFile(userDateMs = 1_000L, groupId = noteToSelf)
        fixture.commit(file)
        val id = file.uniqueId()
        fixture.stream.loadConversation(noteToSelf)
        fixture.beforeTheDelete(file)

        val outcome = fixture.optimisticWriter.deleteFile(
            ChatMessageStreamTestFixture.chatDriveId, id, recipients = null,
        )
        assertEquals(MutationOutcome.Queued, outcome)

        // Waits for the live batch, which either drops the message or leaves a tombstone.
        withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                while (fixture.stream.messageInWindow(noteToSelf, id)?.isDeleted == false) delay(10)
            }
        }
        assertNull(fixture.stream.messageInWindow(noteToSelf, id))
        fixture.close()
    }
}
