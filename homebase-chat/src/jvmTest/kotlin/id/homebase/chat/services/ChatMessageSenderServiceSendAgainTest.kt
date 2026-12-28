package id.homebase.chat.services

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
import id.homebase.api.client.drives.files.TransferStatus
import id.homebase.api.client.drives.upload.SendFileRequest
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.ContactKeysWrapper
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A message my server has, sent again to the recipients its server couldn't deliver it to. */
class ChatMessageSenderServiceSendAgainTest {

    private val conversationId = Uuid.random()

    @Test
    fun `only failed sends to someone still in the conversation are made again`() = withSender { service, _ ->
        val history = listOf(
            entry("bob.test", TransferStatus.RecipientKeysUnavailable),
            entry("carol.test", TransferStatus.Delivered),
            entry("dave.test", TransferStatus.RecipientServerNotResponding, isInOutbox = true),
            entry("erin.test", TransferStatus.SourceFileDoesNotAllowDistribution),
            entry("left.test", TransferStatus.RecipientIdentityReturnedAccessDenied),
        )

        assertEquals(listOf("bob.test"), service.sendsToRetry(conversationId, history).map { it.recipient })
    }

    @Test
    fun `nothing is sent again to a group I have left`() = withSender { service, _ ->
        lookup.register(lookup.getConversationById(conversationId)!!.copy(conversationState = ConversationState.Left))

        assertEquals(emptyList(), service.sendsToRetry(conversationId, listOf(entry("bob.test", TransferStatus.RecipientKeysUnavailable))))
    }

    @Test
    fun `the stored file goes to the failed recipients with a new message push`() = withSender { service, sent ->
        val msg = message()

        service.sendAgain(msg, listOf(entry("bob.test", TransferStatus.RecipientKeysUnavailable))) {
            assertEquals(setOf(OdinId("bob.test")), it)
        }

        val (path, request) = sent.single()
        assertTrue(path.endsWith("/files/${msg.fileId}/send"), path)
        assertEquals(listOf(OdinId("bob.test")), request.recipients)
        assertTrue(request.useAppNotification)
        assertEquals(msg.id.toString(), request.appNotificationOptions?.tagId)
        assertEquals(conversationId.toString(), request.appNotificationOptions?.typeId)
        assertEquals("You have a new message in test", request.appNotificationOptions?.unEncryptedMessage)
    }

    @Test
    fun `someone who has an earlier version gets no push`() = withSender { service, sent ->
        service.sendAgain(
            message(),
            listOf(
                entry("bob.test", TransferStatus.RecipientKeysUnavailable),
                entry("carol.test", TransferStatus.SendingServerTooManyAttempts, delivered = Uuid.random()),
            ),
        ) {}

        val pushed = sent.associate { (_, request) -> request.recipients.single().domainName to request.useAppNotification }
        assertEquals(mapOf("bob.test" to true, "carol.test" to false), pushed)
        assertNull(sent.single { !it.second.useAppNotification }.second.appNotificationOptions)
    }

    @Test
    fun `someone my server didn't queue it for isn't among those it was sent to`() = withSender(status = "enqueuedFailed") { service, _ ->
        service.sendAgain(message(), listOf(entry("bob.test", TransferStatus.RecipientKeysUnavailable))) {
            assertEquals(emptySet(), it)
        }
    }

    @Test
    fun `the key someone's server refused is dropped, so the next message is sealed to their current one`() = withSender { service, _ ->
        val me = ChatMessageStreamTestFixture.testIdentityId
        listOf("bob.test", "carol.test").forEach { keys.replace(me, it, null, 0L, emptyList()) }

        service.sendAgain(
            message(),
            listOf(
                entry("bob.test", TransferStatus.RecipientIdentityReturnedSealedToUnknownKey),
                entry("carol.test", TransferStatus.SendingServerTooManyAttempts),
            ),
        ) {}

        assertEquals(listOf("carol.test"), keys.allHeld(me))
    }

    private lateinit var lookup: SeedableConversationLookup
    private lateinit var keys: ContactKeysWrapper

    private fun withSender(
        status: String = "enqueued",
        block: suspend (ChatMessageSenderService, sent: List<Pair<String, SendFileRequest>>) -> Unit,
    ) = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val sent = mutableListOf<Pair<String, SendFileRequest>>()
            val service = fixture.build(engineHandler = { call ->
                val json = CryptoHelper.decryptContentAsString((call.body as TextContent).text, ByteArray(16))
                val request = OdinSystemSerializer.deserialize<SendFileRequest>(json)
                sent += call.url.encodedPath to request
                val statuses = request.recipients.joinToString { "\"${it.domainName}\":\"$status\"" }
                respond("""{"recipientStatus":{$statuses}}""", HttpStatusCode.OK)
            })
            fixture.seedConversation(conversationId, others = listOf("bob.test", "carol.test", "dave.test", "erin.test"))
            lookup = fixture.conversationLookup
            keys = fixture.dbm.contactKeys
            block(service, sent)
        }
    }

    private fun entry(recipient: String, status: TransferStatus, isInOutbox: Boolean = false, delivered: Uuid? = null) =
        RecipientTransferHistoryEntry(
            recipient = recipient,
            lastUpdated = 0,
            latestTransferStatus = status,
            isInOutbox = isInOutbox,
            latestSuccessfullyDeliveredVersionTag = delivered?.toString(),
        )

    private fun message() = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = conversationId,
        content = "hello",
        userDate = Instant.fromEpochMilliseconds(0),
        modified = null,
        created = Instant.fromEpochMilliseconds(0),
        originalAuthor = null,
        sender = null,
        displayName = "",
        localReadTimestamp = null,
        isDeleted = false,
        isPendingSend = false,
        versionTag = Uuid.NIL,
        messageAppData = MessageAppData(),
        reactionPreview = null,
        previewThumbnail = null,
        payloads = null,
        keyHeader = KeyHeader.empty(),
        hasMore = false,
    )
}
