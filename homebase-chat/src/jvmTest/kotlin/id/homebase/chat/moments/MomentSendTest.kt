package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageSenderServiceTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentSendTest {

    private val hash0 = Uuid.random()
    private val hash1 = Uuid.random()

    private fun target(conversationId: Uuid) = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = conversationId,
        content = "",
        userDate = Instant.fromEpochMilliseconds(1_000),
        modified = null,
        created = Instant.fromEpochMilliseconds(1_000),
        originalAuthor = OdinId("alice.test"),
        sender = OdinId("alice.test"),
        displayName = "Alice",
        localReadTimestamp = null,
        isPendingSend = false,
        versionTag = Uuid.NIL,
        messageAppData = MessageAppData(
            sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web0" to hash0, "chat_web1" to hash1)),
        ),
        reactionPreview = null,
        previewThumbnail = null,
        payloads = persistentListOf(
            PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg"),
            PayloadDescriptor(key = "chat_web1", contentType = "image/jpeg"),
            PayloadDescriptor(key = "chat_links", contentType = "image/png"),
        ),
        keyHeader = KeyHeader.empty(),
        hasMore = false,
    )

    @Test
    fun descriptorMarking_copiesOnlyTheChosenHashes() {
        val target = target(Uuid.random())
        val one = MomentDescriptor.marking(target, listOf("chat_web1"))
        assertEquals(target.id, one.target)
        assertEquals(mapOf("chat_web1" to hash1), one.sourceHashes)
        assertEquals(mapOf("chat_web0" to hash0, "chat_web1" to hash1), MomentDescriptor.marking(target, null).sourceHashes)
    }

    @Test
    fun descriptorMarking_ofAMomentMessage_copiesItsDescriptorHashes() {
        val conversationId = Uuid.random()
        val shared = target(conversationId).copy(
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hash0))),
        )
        assertEquals(mapOf("chat_web0" to hash0), MomentDescriptor.marking(shared, null).sourceHashes)
    }

    @Test
    fun resolvingAMarkOfAMomentMessage_takesTheHashesFromItsDescriptor() {
        val conversationId = Uuid.random()
        val shared = target(conversationId).copy(
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hash0))),
        )
        val mark = target(conversationId).copy(
            id = Uuid.random(),
            payloads = null,
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(MomentDescriptor(target = shared.id, keys = listOf("chat_web0"))),
        )
        assertEquals(mapOf("chat_web0" to hash0), resolveMoments(listOf(mark), mapOf(shared.id to shared)).single().sourceHashes)
    }

    @Test
    fun aMarkersCopiedHash_neverOverridesTheTargetsOwn() {
        val photos = target(Uuid.random())
        val forged = photos.copy(
            id = Uuid.random(),
            payloads = null,
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(
                MomentDescriptor(
                    target = photos.id,
                    keys = listOf("chat_web0"),
                    sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web0" to Uuid.random())),
                ),
            ),
        )
        assertEquals(mapOf("chat_web0" to hash0), resolveMoments(listOf(forged), mapOf(photos.id to photos)).single().sourceHashes)
    }

    @Test
    fun aBackdatedMoment_doesNotWinTheDuplicateCheck() {
        val conversationId = Uuid.random()
        fun shared(userDateMs: Long, createdMs: Long) = target(conversationId).copy(
            id = Uuid.random(),
            userDate = Instant.fromEpochMilliseconds(userDateMs),
            created = Instant.fromEpochMilliseconds(createdMs),
            payloads = persistentListOf(PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg")),
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hash0))),
        )
        val honest = shared(userDateMs = 2_000, createdMs = 2_000)
        val backdated = shared(userDateMs = 1, createdMs = 3_000)

        assertEquals(listOf(honest.id), resolveMoments(listOf(backdated, honest), emptyMap()).map { it.momentMessageId })
    }

    @Test
    fun aMark_neverBeatsTheMomentItMarks() {
        val conversationId = Uuid.random()
        val shared = target(conversationId).copy(
            created = Instant.fromEpochMilliseconds(2_000),
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hash0))),
        )
        val mark = target(conversationId).copy(
            id = Uuid.random(),
            created = Instant.fromEpochMilliseconds(1_000),
            payloads = null,
            messageAppData = MessageAppData(),
            messageContent = MessageContent.Moment(MomentDescriptor(target = shared.id)),
        )
        assertEquals(listOf(shared.id), resolveMoments(listOf(mark, shared), mapOf(shared.id to shared)).map { it.momentMessageId })
    }

    @Test
    fun markMoment_sendsAMomentWithoutAPush() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val conversationId = fixture.seedConversation(others = listOf("alice.test"))
            val messageId = Uuid.random()

            service.markMoment(messageId = messageId, target = target(conversationId), payloadKeys = listOf("chat_web0"))

            val row = fixture.drainOutboxInDependencyOrder().single { it.uniqueId == messageId }
            assertEquals(DriveOutboxUploader.UploadNewFile, row.uploadType)
            val request = OdinSystemSerializer.deserialize<UploadFileRequest>(row.json.decodeToString())
            assertEquals(false, request.transitOptions?.useAppNotification)
            assertEquals(listOf(OdinId("alice.test")), request.transitOptions?.recipients)
            assertEquals(ChatProtocol.ChatMomentMessageDataType, request.metadata.appData.dataType)
        }
    }

    @Test
    fun markMoment_refusesAPayloadThatIsNotPhotoOrVideo() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val conversationId = fixture.seedConversation(others = listOf("alice.test"))
            assertFailsWith<IllegalArgumentException> {
                service.markMoment(messageId = Uuid.random(), target = target(conversationId), payloadKeys = listOf("chat_links"))
            }
            assertEquals(0L, fixture.outboxRowCount())
        }
    }
}
