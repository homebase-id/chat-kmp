@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import id.homebase.chat.services.outbox.MutationOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.ExperimentalUuidApi

class NoteToSelfDeleteLeavesNoTraceTest {

    @Test
    fun deletingAMessageInNoteToSelf_removesItFromTheOpenChat() = runTest {
        val fixture = ChatMessageStreamTestFixture.build(this)
        val noteToSelf = ChatProtocol.ConversationWithYourselfId
        val file = fixture.buildMessageFile(userDateMs = 1_000L, groupId = noteToSelf)
        fixture.commit(file)
        val id = file.uniqueId()
        fixture.stream.loadConversation(noteToSelf)

        val outcome = fixture.optimisticWriter.deleteFile(
            ChatMessageStreamTestFixture.chatDriveId, id, recipients = null,
        )
        assertEquals(MutationOutcome.Queued, outcome)

        // The live batch either drops the message or, before the fix, turns it into a tombstone.
        withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                while (fixture.stream.messageInWindow(noteToSelf, id)?.isDeleted == false) delay(10)
            }
        }
        assertNull(fixture.stream.messageInWindow(noteToSelf, id))
        fixture.close()
    }
}
