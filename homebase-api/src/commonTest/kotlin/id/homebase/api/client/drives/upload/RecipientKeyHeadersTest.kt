package id.homebase.api.client.drives.upload

import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** odin-core's shape: the recipient's domain in lower case, to a key header like any other. */
class RecipientKeyHeadersTest {

    private val frodo = OdinId("Frodo.DotYou.Cloud")
    private val sealed = EncryptedKeyHeader(type = EncryptionType.Sealed, iv = ByteArray(16) { 1 }, encryptedAesKey = ByteArray(8) { 2 })

    private inline fun <reified T> json(value: T): JsonObject = OdinSystemSerializer.json.encodeToJsonElement(value).jsonObject

    @Test
    fun theSendOptionsAnUpdateAndASendEachCarryTheSealedHeaderByLowerCaseDomain() {
        val expected = buildJsonObject { put("frodo.dotyou.cloud", json(sealed)) }
        val update = FileUpdateInstructionSet(
            transferIv = ByteArray(16),
            locale = UpdateLocale.Local,
            recipients = listOf(frodo),
            manifest = UpdateManifest(),
            recipientKeyHeaders = mapOf(frodo to sealed),
        )
        for (sent in listOf(
            json(TransitOptions(recipients = listOf(frodo), recipientKeyHeaders = mapOf(frodo to sealed))),
            json(update),
            json(SendFileRequest(recipients = listOf(frodo), recipientKeyHeaders = mapOf(frodo to sealed))),
        )) {
            assertEquals(expected, sent.getValue("recipientKeyHeaders"))
        }
    }

    @Test
    fun withoutSealedHeadersNothingIsSent() {
        assertFalse("recipientKeyHeaders" in json(TransitOptions(recipients = listOf(frodo))))
        assertFalse("recipientKeyHeaders" in json(SendFileRequest(recipients = listOf(frodo))))
    }

    @Test
    fun aSendResultReadsEachRecipientsStatus() {
        val result = OdinSystemSerializer.json.decodeFromString<SendFileResult>("""{"recipientStatus":{"frodo.dotyou.cloud":"enqueuedFailed"}}""")
        assertEquals(mapOf(frodo to TransferUploadStatus.EnqueuedFailed), result.recipientStatus)
    }
}
