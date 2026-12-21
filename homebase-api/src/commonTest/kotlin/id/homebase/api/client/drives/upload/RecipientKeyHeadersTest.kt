package id.homebase.api.client.drives.upload

import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** odin-core's shape: the recipient's domain in lower case, to a key header like any other. */
class RecipientKeyHeadersTest {

    private val frodo = OdinId("Frodo.DotYou.Cloud")
    private val sealed = EncryptedKeyHeader(type = EncryptionType.Sealed, iv = ByteArray(16) { 1 }, encryptedAesKey = ByteArray(8) { 2 })

    private fun JsonObject.keyHeadersOf(): JsonObject = getValue("recipientKeyHeaders").jsonObject

    private inline fun <reified T> json(value: T): JsonObject = Json.parseToJsonElement(OdinSystemSerializer.json.encodeToString(value)).jsonObject

    @Test
    fun transitOptionsSendEachRecipientsSealedHeaderByLowerCaseDomain() {
        val options = json(TransitOptions(recipients = listOf(frodo), recipientKeyHeaders = mapOf(frodo to sealed)))
        assertEquals(setOf("frodo.dotyou.cloud"), options.keyHeadersOf().keys)
        assertEquals(json(sealed), options.keyHeadersOf().getValue("frodo.dotyou.cloud").jsonObject)
    }

    @Test
    fun withoutSealedHeadersNothingIsSent() {
        assertFalse("recipientKeyHeaders" in json(TransitOptions(recipients = listOf(frodo))))
        assertFalse("recipientKeyHeaders" in json(SendFileRequest(recipients = listOf(frodo))))
    }

    @Test
    fun anUpdateAndASendCarryThemTheSameWay() {
        val update = FileUpdateInstructionSet(
            transferIv = ByteArray(16),
            locale = UpdateLocale.Local,
            recipients = listOf(frodo),
            manifest = UpdateManifest(),
            recipientKeyHeaders = mapOf(frodo to sealed),
        )
        val send = SendFileRequest(recipients = listOf(frodo), recipientKeyHeaders = mapOf(frodo to sealed))
        assertEquals(json(update).keyHeadersOf(), json(send).keyHeadersOf())
    }

    @Test
    fun aSendResultReadsEachRecipientsStatus() {
        val result = OdinSystemSerializer.json.decodeFromString<SendFileResult>("""{"recipientStatus":{"frodo.dotyou.cloud":"enqueuedFailed"}}""")
        assertEquals(mapOf(frodo to TransferUploadStatus.EnqueuedFailed), result.recipientStatus)
    }
}
