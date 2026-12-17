package id.homebase.chat.moments

import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.crypto.PhotoUniqueId
import id.homebase.api.image.SendQuality
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatMessageSenderServiceTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.DiskFileOperationsProvider
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.services.convo.FakePayloadBundleEncryptor
import id.homebase.upload.ContentHashes
import id.homebase.upload.PayloadBundle
import id.homebase.upload.PayloadBundleEncryptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.uuid.Uuid

/** Share as moment from Photos: one moment, each item's Photos ID as its source hash (UPLOADS.md section 3.8). */
class MomentShareFromPhotosTest {
    private val photo = javaClass.getResourceAsStream("/test_images/little_gradient_whitespace.jpg")!!.readBytes()

    @Test
    fun threePhotosFromPhotosGoAsOneMomentWithTheDescriptionAndEachPhotosIdAsItsHash() = runTest {
        DiskFileOperationsProvider().use { fileOps ->
            ChatMessageSenderServiceTestFixture().use { fixture ->
                val built = mutableListOf<String>()
                val encryptor = object : PayloadBundleEncryptor by FakePayloadBundleEncryptor() {
                    override suspend fun encryptBundle(uniqueId: Uuid, bundle: PayloadBundle?, aesKey: SecureByteArray, scope: CoroutineScope, hashes: ContentHashes?): PayloadBundle {
                        built += bundle?.payloads.orEmpty().map { it.key }
                        return bundle!!
                    }
                }
                val service = fixture.build(scope = this, fileOps = fileOps, encryptorOverride = encryptor)
                val conversationId = fixture.seedConversation(others = listOf("alice.test"))
                val photosIds = List(3) { Uuid.random() }
                val attachments = photosIds.map { id ->
                    AttachmentInput(filePath = fileOps.writeBytesToTempFile(photo, "photos_", ".jpg"), contentType = "image/jpeg", sourceHash = id)
                }
                val messageId = Uuid.random()

                service.shareMoment(messageId, conversationId, "  Kyoto, day 3  ", attachments, UnixTimeUtc.now(), fileOps, SendQuality.Standard)

                val row = fixture.drainOutboxInDependencyOrder().single { it.uniqueId == messageId }
                val request = OdinSystemSerializer.deserialize<UploadFileRequest>(row.json.decodeToString())
                assertEquals(ChatProtocol.ChatMomentMessageDataType, request.metadata.appData.dataType)
                val stored = fixture.dbm.driveMainIndex.selectHomebaseFileByUnique(fixture.testIdentityId, fixture.chatDriveId, messageId)!!
                assertEquals(listOf("chat_web0", "chat_web1", "chat_web2"), built, "one message carries all three")
                val descriptor = (MessageContentParser.parse(stored.fileMetadata.appData.dataType, stored.fileMetadata.appData.content) as MessageContent.Moment).descriptor!!
                assertEquals("Kyoto, day 3", descriptor.description)
                assertEquals(mapOf("chat_web0" to photosIds[0], "chat_web1" to photosIds[1], "chat_web2" to photosIds[2]), descriptor.sourceHashes)
                val bytesHash = PhotoUniqueId.fromContentDigests(listOf(Blake3Hasher().apply { update(photo) }.digest()))
                assertNotEquals(bytesHash, descriptor.sourceHashes["chat_web0"], "the Photos ID, not the downloaded bytes' hash")
            }
        }
    }
}
