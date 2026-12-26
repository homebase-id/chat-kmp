package id.homebase.chat.services.convo

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.StatusMessageData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest

class StatusMessageDispatchTest {

    private fun statusFile(status: StatusMessage, author: String?, createdMs: Long = 1_000L, fileState: FileState = FileState.Active) = file(
        Uuid.random(), ChatProtocol.MessageFileType, OdinSystemSerializer.serialize(StatusMessageData(status)), author?.let(::OdinId), createdMs,
        dataType = ChatProtocol.ChatStatusMessageDataType, fileState = fileState,
    )

    private class Calls {
        val log = mutableListOf<String>()
        val onDesignated: suspend (OdinId, HomebaseFile) -> Unit = { s, _ -> log += "designated:${s.domainName}" }
        val onRevoked: suspend (OdinId, HomebaseFile) -> Unit = { s, _ -> log += "revoked:${s.domainName}" }
        val onHeal: suspend (StatusMessageData, OdinId, HomebaseFile) -> Unit = { _, s, _ -> log += "heal:${s.domainName}" }
    }

    @Test
    fun designationThenRevocationDispatchInOrder() = runTest {
        val calls = Calls()
        dispatchStatusMessages(
            listOf(
                statusFile(StatusMessage.EmergencyContactDesignated, "sam.example"),
                statusFile(StatusMessage.EmergencyContactRevoked, "sam.example"),
            ),
            calls.onHeal,
            calls.onDesignated,
            calls.onRevoked,
        )
        assertEquals(listOf("designated:sam.example", "revoked:sam.example"), calls.log)
    }

    @Test
    fun healGoesToItsOwnHandler() = runTest {
        val calls = Calls()
        dispatchStatusMessages(
            listOf(statusFile(StatusMessage.GroupHealRequested, "sam.example")),
            calls.onHeal,
            calls.onDesignated,
            calls.onRevoked,
        )
        assertEquals(listOf("heal:sam.example"), calls.log)
    }

    @Test
    fun otherStatusesAndOwnCopiesAreIgnored() = runTest {
        val calls = Calls()
        dispatchStatusMessages(
            listOf(
                statusFile(StatusMessage.ConversationTitleUpdated, "sam.example"),
                statusFile(StatusMessage.EmergencyContactDesignated, author = null),
            ),
            calls.onHeal,
            calls.onDesignated,
            calls.onRevoked,
        )
        assertEquals(emptyList(), calls.log)
    }

    @Test
    fun scanReturnsActiveStatusMessagesOldestFirst() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            fixture.build(scope = this)
            val drive = fixture.chatDriveId
            val newer = statusFile(StatusMessage.EmergencyContactRevoked, "sam.example", createdMs = 2_000L)
            val older = statusFile(StatusMessage.EmergencyContactDesignated, "sam.example", createdMs = 1_000L)
            val consumed = statusFile(
                StatusMessage.EmergencyContactDesignated,
                "frodo.example",
                fileState = FileState.Deleted,
            )
            listOf(newer, older, consumed).forEach { fixture.insertHomebaseFile(it) }

            val scanned = activeStatusMessageFiles(fixture.dbm, fixture.testIdentityId, drive)

            assertEquals(
                listOf(older.fileMetadata.appData.uniqueId, newer.fileMetadata.appData.uniqueId),
                scanned.map { it.fileMetadata.appData.uniqueId },
            )
        }
    }

    @Test
    fun scanStartsAfterTheWatermark() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            fixture.build(scope = this)
            val drive = fixture.chatDriveId
            val before = statusFile(StatusMessage.EmergencyContactDesignated, "sam.example", createdMs = 1_000L)
            val after = statusFile(StatusMessage.EmergencyContactDesignated, "frodo.example", createdMs = 3_000L)
            listOf(before, after).forEach { fixture.insertHomebaseFile(it) }

            val scanned = activeStatusMessageFiles(fixture.dbm, fixture.testIdentityId, drive, UnixTimeUtc(2_000L))

            assertEquals(listOf(after.fileMetadata.appData.uniqueId), scanned.map { it.fileMetadata.appData.uniqueId })
        }
    }
}
