package id.homebase.chat.services

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.crypto.PhotoUniqueId
import id.homebase.api.image.SendQuality
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.viewonce.sendAttachmentsMessage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class ChatSourceHashTest {
    private val photo = javaClass.getResourceAsStream("/test_images/little_gradient_whitespace.jpg")!!.readBytes()
    private val photosId = PhotoUniqueId.fromContentDigests(listOf(Blake3Hasher().apply { update(photo) }.digest()))

    @Test
    fun aMessageWithSourceHashesRoundTripsUnderAShortKey() {
        val data = MessageAppData(message = JsonPrimitive("hi"), sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web0" to photosId)))
        val json = OdinSystemSerializer.serialize(data)
        assertTrue("\"sh\":{\"chat_web0\":\"$photosId\"}" in json, json)
        assertEquals(data, OdinSystemSerializer.deserialize<MessageAppData>(json))
    }

    @Test
    fun aMessageWithoutThemWritesNoKeyAndAnOlderAppsMessageStillParses() {
        assertFalse("sh" in OdinSystemSerializer.serialize(MessageAppData(message = JsonPrimitive("hi"))))
        val older = OdinSystemSerializer.deserialize<MessageAppData>("""{"message":"hi","deliveryStatus":20,"isEdited":false,"version":1}""")
        assertEquals("hi", older.getMessage())
        assertTrue(older.sourceHashes.isEmpty())
    }

    @Test
    fun aHashAnotherClientWroteWrongDropsOnlyThatEntry() {
        val data = OdinSystemSerializer.deserialize<MessageAppData>(
            """{"message":"hi","version":1,"sh":{"chat_web0":"abc123","chat_web1":"$photosId","chat_web2":7}}""",
        )
        assertEquals("hi", data.getMessage())
        assertEquals(mapOf("chat_web1" to photosId), data.sourceHashes)
    }

    @Test
    fun aHashFoundAtEncryptionIsAddedToTheMessagesOwn() {
        val video = Uuid.random()
        val sent = MessageAppData(message = JsonPrimitive("hi"), version = 1, sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web0" to photosId)))
        val written = MessageAppData.contentWithSourceHashes(OdinSystemSerializer.serialize(sent), mapOf("chat_web1" to video))
        val read = OdinSystemSerializer.deserialize<MessageAppData>(assertNotNull(written))
        assertEquals(sent.copy(sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web0" to photosId, "chat_web1" to video))), read)
    }

    @Test
    fun aHashThatWouldOverfillTheHeaderIsLeftOut() {
        val full = MessageAppData(message = JsonPrimitive("x".repeat(HomebaseProtocol.MaxHeaderContentBytes)))
        assertEquals(null, MessageAppData.contentWithSourceHashes(OdinSystemSerializer.serialize(full), mapOf("chat_web0" to photosId)))
    }

    @Test
    fun aLongReplyWithAHashOnEveryPayloadTheServerTakesStillFitsTheHeader() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture -> DiskFileOperationsProvider().use { fileOps ->
            val service = fixture.build(fileOps = fileOps)
            val hashes = (0 until HomebaseProtocol.MaxPayloadsPerFile - 1).associate { "chat_web$it" to Uuid.random() }
            val tiny = EmbeddedThumb(20, 20, "image/webp", Base64Bytes(ByteArray(768)))
            val reply = ReplyPreview(Uuid.random(), "someone.with.a.long.identity.example.com", "\uD83D\uDE00".repeat(80), tiny)
            val data = MessageAppData(replyPreview = reply, message = JsonPrimitive("\uD83D\uDE00".repeat(5000)), sourceHashesJson = MessageAppData.sourceHashesJson(hashes))

            val built = service.buildMessageContentAndBundle(data, null, fileOps)

            assertTrue(HomebaseProtocol.fitsHeaderContent(built.headerContent))
            assertEquals(hashes, OdinSystemSerializer.deserialize<MessageAppData>(built.headerContent).sourceHashes)
        } }
    }

    @Test
    fun theSamePictureSentTwiceIsTwoMessagesWithOneSourceHash() = runTest {
        DiskFileOperationsProvider().use { fileOps ->
            ChatMessageSenderServiceTestFixture().use { fixture ->
                val service = fixture.build(scope = this, fileOps = fileOps)
                val conversationId = fixture.seedConversation(others = listOf("alice.test"))
                val path = fileOps.writeBytesToTempFile(photo, "pick", ".jpg")
                val ids = List(2) { Uuid.random() }
                for (id in ids) {
                    service.sendAttachmentsMessage(
                        viewOnce = false,
                        messageId = id,
                        conversationId = conversationId,
                        text = "",
                        attachments = listOf(AttachmentInput(filePath = path, contentType = "image/jpeg")),
                        replyTo = null,
                        sentAt = UnixTimeUtc.now(),
                        fileOperationsProvider = fileOps,
                        quality = SendQuality.Standard,
                    )
                }
                assertNotEquals(ids[0], ids[1])
                assertEquals(ids.toSet(), fixture.drainOutboxInDependencyOrder().map { it.uniqueId }.toSet())
                for (id in ids) {
                    val content = assertNotNull(
                        fixture.dbm.driveMainIndex.selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, id)
                            ?.fileMetadata?.appData?.content,
                    )
                    assertEquals(mapOf("chat_web0" to photosId), OdinSystemSerializer.deserialize<MessageAppData>(content).sourceHashes)
                }
            }
        }
    }
}
