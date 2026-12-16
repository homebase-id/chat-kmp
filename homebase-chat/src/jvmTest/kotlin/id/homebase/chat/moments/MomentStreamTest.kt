package id.homebase.chat.moments

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.OdinId
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatMessageStreamTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.SeedableConversationLookup
import id.homebase.chat.services.testConversation
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.chat.services.mapToMessageData
import id.homebase.chat.services.uniqueId
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentStreamTest {

    private val conversations = SeedableConversationLookup(ChatMessageStreamTestFixture.testDomain)
    private val anna = "anna.test"
    private val ben = "ben.test"
    private val hashA = Uuid.random()
    private val hashB = Uuid.random()
    private val hashC = Uuid.random()

    private fun media(vararg keys: String) = keys.map { PayloadDescriptor(key = it, contentType = "image/jpeg") }

    private fun HomebaseFile.with(dataType: Int, content: String, payloads: List<PayloadDescriptor>) = copy(
        fileMetadata = fileMetadata.copy(
            appData = fileMetadata.appData.copy(dataType = dataType, content = content),
            payloads = payloads,
        ),
    )

    private suspend fun ChatMessageStreamTestFixture.mediaMessage(
        at: Long,
        author: String,
        hashes: Map<String, Uuid>,
        payloads: List<PayloadDescriptor> = media(*hashes.keys.toTypedArray()),
    ): Uuid {
        val content = OdinSystemSerializer.serialize(
            MessageAppData(version = 1, sourceHashesJson = MessageAppData.sourceHashesJson(hashes)),
        )
        val file = buildMessageFile(at, author = author).with(0, content, payloads)
        commit(file)
        return file.uniqueId()
    }

    private suspend fun ChatMessageStreamTestFixture.moment(
        at: Long,
        author: String,
        descriptor: MomentDescriptor,
        payloads: List<PayloadDescriptor> = emptyList(),
    ): Uuid {
        val content = MessageContentParser.serialize(MessageContent.Moment(descriptor))
        val file = buildMessageFile(at, author = author).with(ChatProtocol.ChatMomentMessageDataType, content, payloads)
        commit(file)
        return file.uniqueId()
    }

    private fun marking(target: Uuid, keys: List<String>?, hashes: Map<String, Uuid> = emptyMap()) =
        MomentDescriptor(target = target, keys = keys, sourceHashesJson = MessageAppData.sourceHashesJson(hashes))

    private fun withStream(block: suspend ChatMessageStreamTestFixture.(MomentStream) -> Unit) = runTest {
        val f = ChatMessageStreamTestFixture.build(this)
        try {
            f.block(MomentStream(f.stream, conversations))
        } finally {
            f.close()
        }
    }

    @Test
    fun newestFirst_bothKindsResolvedToTheirMedia() = withStream { stream ->
        val photos = mediaMessage(1_000, anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        val shared = moment(
            2_000, anna, MomentDescriptor.shared("Temple", mapOf("chat_web0" to hashC)), media("chat_web0"),
        )
        val marked = moment(3_000, ben, marking(photos, listOf("chat_web1")))

        val moments = stream.momentsIn(ChatMessageStreamTestFixture.conversationId)

        assertEquals(listOf(marked, shared), moments.map { it.momentMessageId })
        val newest = moments[0]
        assertEquals(photos, newest.source.id)
        assertEquals(listOf("chat_web1"), newest.payloads.map { it.key })
        assertEquals(mapOf("chat_web1" to hashB), newest.sourceHashes)
        assertEquals(ben, newest.sharedBy?.domainName)
        val older = moments[1]
        assertEquals(shared, older.source.id)
        assertEquals("Temple", older.description)
        assertEquals(mapOf("chat_web0" to hashC), older.sourceHashes)
    }

    @Test
    fun aMarkWithoutKeys_takesEveryPhotoOfTheTarget() = withStream { stream ->
        val photos = mediaMessage(1_000, anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        moment(2_000, ben, marking(photos, keys = null))

        val moment = stream.momentsIn(ChatMessageStreamTestFixture.conversationId).single()
        assertEquals(listOf("chat_web0", "chat_web1"), moment.payloads.map { it.key })
    }

    @Test
    fun aSourceHashAppearsOnce_theEarliestMomentKeepsIt() = withStream { stream ->
        val photos = mediaMessage(1_000, anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        val first = moment(2_000, anna, MomentDescriptor.shared("", mapOf("chat_web0" to hashA)), media("chat_web0"))
        val sameAgain = moment(3_000, ben, marking(photos, listOf("chat_web0"), mapOf("chat_web0" to hashA)))
        val partly = moment(4_000, ben, marking(photos, keys = null))

        val moments = stream.momentsIn(ChatMessageStreamTestFixture.conversationId)

        assertEquals(listOf(partly, first), moments.map { it.momentMessageId })
        assertEquals(listOf("chat_web1"), moments[0].payloads.map { it.key }, "the later moment loses the photo the earlier holds")
        assertFalse(sameAgain in moments.map { it.momentMessageId })
    }

    @Test
    fun aMarkWhoseTargetIsMissing_isSkipped() = withStream { stream ->
        moment(2_000, ben, marking(Uuid.random(), keys = null))
        val photos = mediaMessage(1_000, anna, mapOf("chat_web0" to hashA))
        val kept = moment(3_000, ben, marking(photos, keys = listOf("chat_web0")))
        moment(4_000, ben, marking(photos, keys = listOf("chat_web7")))

        assertEquals(listOf(kept), stream.momentsIn(ChatMessageStreamTestFixture.conversationId).map { it.momentMessageId })
    }

    @Test
    fun otherMessagesAreNotMoments() = withStream { stream ->
        mediaMessage(1_000, anna, mapOf("chat_web0" to hashA))
        commit(buildMessageFile(2_000, author = ben))

        assertEquals(emptyList(), stream.momentsIn(ChatMessageStreamTestFixture.conversationId))
    }

    @Test
    fun twoMarksOfAPhotoWithoutHash_showItOnce() = withStream { stream ->
        val photos = mediaMessage(1_000, anna, emptyMap(), payloads = media("chat_web0"))
        val first = moment(2_000, ben, marking(photos, keys = null))
        moment(3_000, anna, marking(photos, keys = listOf("chat_web0")))

        assertEquals(listOf(first), stream.momentsIn(ChatMessageStreamTestFixture.conversationId).map { it.momentMessageId })
    }

    @Test
    fun aMarkOfASharedMoment_isTheSamePictureAsIt() = withStream { stream ->
        val shared = moment(1_000, anna, MomentDescriptor.shared("", mapOf("chat_web0" to hashA)), media("chat_web0"))
        val photos = mediaMessage(2_000, ben, mapOf("chat_web0" to hashA))
        moment(3_000, ben, marking(photos, keys = null))
        val markOfShared = moment(4_000, ben, marking(shared, keys = null))

        val moments = stream.momentsIn(ChatMessageStreamTestFixture.conversationId)
        assertEquals(listOf(shared), moments.map { it.momentMessageId }, "both later moments repeat hashA")
        assertEquals(mapOf("chat_web0" to hashA), moments.single().sourceHashes)
        assertFalse(markOfShared in moments.map { it.momentMessageId })
    }

    @Test
    fun aStickerIsNeverMomentMedia() = withStream { stream ->
        val sticker = PayloadDescriptor(key = "chat_web1", contentType = "image/png", descriptorContent = """{"isSticker":true}""")
        val photos = mediaMessage(1_000, anna, emptyMap(), payloads = media("chat_web0") + sticker)
        moment(2_000, ben, marking(photos, keys = null))

        assertEquals(listOf("chat_web0"), stream.momentsIn(ChatMessageStreamTestFixture.conversationId).single().payloads.map { it.key })
    }

    @Test
    fun aMomentThatFailsToMap_keepsItsDataType() = withStream { _ ->
        val broken = buildMessageFile(1_000, author = anna).let {
            it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(dataType = ChatProtocol.ChatMomentMessageDataType, content = null)))
        }
        val mapped = assertNotNull(mapToMessageData(broken, credentialsManager))
        assertEquals("Failed to parse message from server", mapped.content)
        assertEquals(ChatProtocol.ChatMomentMessageDataType, mapped.dataType)
    }

    @Test
    fun theExitCutoff_hidesLaterMomentsAndTheirTargets() = withStream { stream ->
        val conversationId = ChatMessageStreamTestFixture.conversationId
        conversations.register(
            testConversation(conversationId, ChatMessageStreamTestFixture.testDomain, listOf(anna)).copy(exitedAt = Instant.fromEpochMilliseconds(2_500)),
        )
        val before = mediaMessage(1_000, anna, mapOf("chat_web0" to hashA))
        val after = mediaMessage(3_000, anna, mapOf("chat_web0" to hashB))
        val kept = moment(2_000, anna, marking(before, keys = null))
        moment(2_200, anna, marking(after, keys = null))
        moment(4_000, anna, marking(before, keys = null, hashes = mapOf("chat_web0" to hashC)))

        assertEquals(listOf(kept), stream.momentsIn(conversationId).map { it.momentMessageId })
    }

    @Test
    fun momentsFlow_rereadsOnMyOptimisticHide() = runTest {
        val f = ChatMessageStreamTestFixture.build(this)
        try {
            val photos = f.mediaMessage(1_000, anna, mapOf("chat_web0" to hashA))
            val marked = f.moment(2_000, ben, marking(photos, null))
            val reads = Channel<List<Uuid>>(Channel.UNLIMITED)
            val collecting = backgroundScope.launch {
                MomentStream(f.stream, conversations).momentsFlow(ChatMessageStreamTestFixture.conversationId, null)
                    .collect { moments -> reads.send(moments.orEmpty().map { it.momentMessageId }) }
            }
            assertEquals(listOf(marked), reads.receive())

            f.optimisticWriter.updateLocalTags(ChatMessageStreamTestFixture.chatDriveId, marked, listOf(ChatProtocol.MomentHiddenTag))

            // The empty window's first value may read again first; no change at all would hang here.
            while (reads.receive().isNotEmpty()) Unit
            collecting.cancel()
        } finally {
            f.close()
        }
    }

    @Test
    fun momentsFlow_aFailedFirstReadGivesNull() = runTest {
        val f = ChatMessageStreamTestFixture.build(this)
        f.close()
        val first = MomentStream(f.stream, conversations).momentsFlow(ChatMessageStreamTestFixture.conversationId, null).first()
        assertNull(first)
    }

    private suspend fun ChatMessageStreamTestFixture.sending(at: Long, author: String, descriptor: MomentDescriptor, payloads: List<PayloadDescriptor> = emptyList()) {
        val content = MessageContentParser.serialize(MessageContent.Moment(descriptor))
        val file = buildMessageFile(at, author = author).with(ChatProtocol.ChatMomentMessageDataType, content, payloads)
        commit(
            file.copy(
                fileMetadata = file.fileMetadata.copy(
                    versionTag = null,
                    localAppData = LocalAppMetadata(tags = listOf(ChatProtocol.isPendingSendTag)),
                ),
            ),
        )
    }

    @Test
    fun momentsIn_leavesOutAMomentStillSending() = withStream { stream ->
        val sent = moment(1_000, anna, MomentDescriptor.shared("Sent", mapOf("chat_web0" to hashA)), media("chat_web0"))
        sending(2_000, anna, MomentDescriptor.shared("Sending", mapOf("chat_web0" to hashB)), media("chat_web0"))

        assertEquals(listOf(sent), stream.momentsIn(ChatMessageStreamTestFixture.conversationId).map { it.momentMessageId })
    }

    @Test
    fun momentsIn_myRetractionStillSendingAlreadyTakesTheMark() = withStream { stream ->
        val photos = mediaMessage(1_000, anna, mapOf("chat_web0" to hashA))
        val marked = moment(2_000, ben, marking(photos, null))
        val conversationId = ChatMessageStreamTestFixture.conversationId
        assertEquals(listOf(marked), stream.momentsIn(conversationId, OdinId(anna)).map { it.momentMessageId })

        sending(3_000, anna, MomentDescriptor.retracting(marked, null))

        assertEquals(emptyList(), stream.momentsIn(conversationId, OdinId(anna)))
    }
}
