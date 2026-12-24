package id.homebase.chat.services

import id.homebase.api.client.drives.files.DriveOutboxUploader
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxUploader
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Deleting a chat message must respect what is queued for it:
 *  - a pending **create** (UploadNewFile, never on the server) → cancel the send,
 *    drop it locally, and enqueue NO server delete.
 *  - a pending **edit** (UpdateFile, the message IS on the server) → cancel the
 *    edit, but STILL delete the message on the server.
 *
 * Regression guard for the trap where `isPendingSend` alone can't tell these
 * apart: an edit re-stamps `isPendingSendTag`, so a sent-then-edited message
 * looks "pending" yet must still be deleted server-side.
 */
class DeleteMessageCancelsPendingTest {

    @Test
    fun delete_pendingCreate_cancelsSend_andEnqueuesNoServerDelete() = runTest {
        ChatMessageActionServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val messageId = fixture.seedDeletableMessage(
                conversationId = Uuid.random(),
                isPendingSend = true,
            )
            // A queued create — the message never reached the server.
            fixture.dbm.outbox.insert(
                driveId = fixture.chatDriveId,
                uniqueId = messageId,
                dependencyUniqueId = null,
                priority = 1L,
                uploadType = DriveOutboxUploader.UploadNewFile,
                json = "{}".encodeToByteArray(),
                filePaths = null,
            )

            assertTrue(service.deleteMessage(messageId, deleteForEveryone = true), "a cancelled create counts as deleted")

            val rows = fixture.drainOutbox()
            assertTrue(
                rows.none { it.uploadType == DriveOutboxUploader.DeleteFile },
                "a never-sent message must NOT enqueue a server delete",
            )
            assertTrue(
                rows.none { it.uniqueId == messageId },
                "the queued create must be cancelled",
            )
            assertNull(
                fixture.dbm.driveMainIndex.selectHomebaseFileByUnique(
                    fixture.testIdentityId, fixture.chatDriveId, messageId,
                ),
                "the optimistic local file must be removed",
            )
        }
    }

    @Test
    fun delete_uploadingCreate_stopsTheUpload_removesItLocally_andDeletesItOnTheServerByUniqueId() = runTest {
        val uploadStarted = CompletableDeferred<Unit>()
        val serverDelete = CompletableDeferred<Outbox>()
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                if (outboxRecord.uploadType == DriveOutboxUploader.DeleteFile) {
                    serverDelete.complete(outboxRecord)
                    return
                }
                uploadStarted.complete(Unit)
                awaitCancellation()
            }
        }
        ChatMessageActionServiceTestFixture(uploader = uploader).use { fixture ->
            val service = fixture.build(scope = this)
            val convoId = fixture.seedOneOnOneConversation(other = "alice.test")
            val messageId = fixture.seedDeletableMessage(conversationId = convoId, isPendingSend = true)
            fixture.dbm.outbox.insert(
                driveId = fixture.chatDriveId,
                uniqueId = messageId,
                dependencyUniqueId = null,
                priority = 1L,
                uploadType = DriveOutboxUploader.UploadNewFile,
                json = "{}".encodeToByteArray(),
                filePaths = null,
            )
            fixture.outboxSync.send()
            withContext(Dispatchers.Default) { withTimeout(10_000) { uploadStarted.await() } }

            assertTrue(service.deleteMessage(messageId, deleteForEveryone = true), "deleting an uploading message deletes it")

            assertNull(fixture.dbm.outbox.selectByDriveAndUnique(fixture.chatDriveId, messageId), "the create is stopped and gone")
            assertNull(
                fixture.dbm.driveMainIndex.selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, messageId),
                "the message is gone locally",
            )
            val delete = withContext(Dispatchers.Default) { withTimeout(10_000) { serverDelete.await() } }
            val request = OdinSystemSerializer.deserialize<DeleteLocalFilesByFileIdRequest>(delete.json.decodeToString())
            assertEquals(listOf(messageId), request.uniqueIds, "the create may have landed: delete it on the server by uniqueId")
            assertEquals(listOf("alice.test"), request.recipients?.map { it.toString() })
        }
    }

    // Checked out with no worker here running it: a zombie that clearCheckout revives, so it can't be stopped.
    @Test
    fun delete_createCheckedOutByNoWorker_isRefused_nothingChanges() = runTest {
        ChatMessageActionServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val messageId = fixture.seedDeletableMessage(
                conversationId = fixture.seedOneOnOneConversation(other = "alice.test"),
                isPendingSend = true,
            )
            fixture.dbm.outbox.insert(
                driveId = fixture.chatDriveId,
                uniqueId = messageId,
                dependencyUniqueId = null,
                priority = 1L,
                uploadType = DriveOutboxUploader.UploadNewFile,
                json = "{}".encodeToByteArray(),
                filePaths = null,
            )
            // Checked out, with no worker running it.
            checkNotNull(fixture.dbm.outbox.checkout())

            assertFalse(service.deleteMessage(messageId, deleteForEveryone = true), "a refused delete reports nothing deleted")

            val row = fixture.dbm.outbox.selectByDriveAndUnique(fixture.chatDriveId, messageId)
            assertNotNull(row, "the in-flight create row must survive")
            assertNotNull(row.checkOutStamp, "the row must remain checked out")
            assertNotNull(
                fixture.dbm.driveMainIndex.selectHomebaseFileByUnique(
                    fixture.testIdentityId, fixture.chatDriveId, messageId,
                ),
                "the local file must be kept — removing it would create a ghost",
            )
            assertTrue(
                fixture.drainOutbox().none { it.uploadType == DriveOutboxUploader.DeleteFile },
                "no server delete may be enqueued for a file whose fileId is not yet server-confirmed",
            )
        }
    }

    @Test
    fun delete_pendingEdit_cancelsEdit_butStillDeletesOnServer() = runTest {
        ChatMessageActionServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val convoId = fixture.seedOneOnOneConversation(other = "alice.test")
            val messageId = fixture.seedDeletableMessage(
                conversationId = convoId,
                // an edit re-stamped isPendingSendTag, so this "looks" pending…
                isPendingSend = true,
            )
            // …but the message IS on the server: what's queued is an EDIT, not a create.
            fixture.dbm.outbox.insert(
                driveId = fixture.chatDriveId,
                uniqueId = messageId,
                dependencyUniqueId = null,
                priority = 1L,
                uploadType = DriveOutboxUploader.UpdateFile,
                json = "{}".encodeToByteArray(),
                filePaths = null,
            )

            assertTrue(service.deleteMessage(messageId, deleteForEveryone = true), "a server delete counts as deleted")

            val rows = fixture.drainOutbox()
            assertTrue(
                rows.none { it.uploadType == DriveOutboxUploader.UpdateFile },
                "the queued edit must be cancelled",
            )
            assertTrue(
                rows.any { it.uploadType == DriveOutboxUploader.DeleteFile },
                "a message already on the server must STILL be deleted there",
            )
        }
    }

    @Test
    fun delete_withoutALocalRow_isNotQueued_andReportsNothingDeleted() = runTest {
        ChatMessageActionServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val convoId = fixture.seedOneOnOneConversation(other = "alice.test")
            val messageId = Uuid.random()
            fixture.seedMessage(conversationId = convoId, senderDomain = fixture.testDomain, userDateMs = 100L, id = messageId)

            assertFalse(service.deleteMessage(messageId, deleteForEveryone = true), "a delete that isn't queued deleted nothing")
            assertTrue(fixture.drainOutbox().none { it.uploadType == DriveOutboxUploader.DeleteFile })
        }
    }
}
