package id.homebase.api.client.drives.files

import id.homebase.api.client.websockets.PeerSendResultNotification
import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransferStatusTest {

    private fun decode(status: String) = OdinSystemSerializer.json.decodeFromString<RecipientTransferHistoryEntry>(
        """{"recipient":"frodo.dotyou.cloud","lastUpdated":0,"latestTransferStatus":"$status","isInOutbox":true}"""
    ).latestTransferStatus

    @Test
    fun serverStatusesDecode_andAnUnknownOneIsUnknown() {
        assertEquals(TransferStatus.RecipientIdentityOutOfStorage, decode("recipientIdentityOutOfStorage"))
        assertEquals(TransferStatus.RecipientIdentityReturnedVersionTagMismatch, decode("recipientIdentityReturnedVersionTagMismatch"))
        assertEquals(TransferStatus.RecipientIdentityReturnedInvalidKeyHeader, decode("recipientIdentityReturnedInvalidKeyHeader"))
        assertEquals(TransferStatus.RecipientIdentityReturnedSealedToUnknownKey, decode("recipientIdentityReturnedSealedToUnknownKey"))
        assertEquals(TransferStatus.RecipientIdentityReturnedFileDeleted, decode("recipientIdentityReturnedFileDeleted"))
        assertEquals(TransferStatus.Unknown, decode("someStatusFromALaterServer"))
    }

    @Test
    fun aMissingStatusIsNone() {
        val entry = OdinSystemSerializer.json.decodeFromString<RecipientTransferHistoryEntry>(
            """{"recipient":"frodo.dotyou.cloud","lastUpdated":0,"isInOutbox":false}"""
        )
        assertEquals(TransferStatus.None, entry.latestTransferStatus)
    }

    @Test
    fun everyStatusReadsBackAsWritten() {
        for (status in TransferStatus.entries) {
            assertEquals(status, OdinSystemSerializer.json.decodeFromString<TransferStatus>(OdinSystemSerializer.json.encodeToString(status)))
        }
    }

    @Test
    fun aSendResultWithAStatusFromALaterServerStillDecodes() {
        val id = "0b8c3a52-5c2e-4b7e-9d0a-3f1e6a7b8c9d"
        val result = OdinSystemSerializer.json.decodeFromString<PeerSendResultNotification>(
            """{"recipient":"frodo.dotyou.cloud","driveId":"$id","globalTransitId":"$id","sentVersionTag":"$id",""" +
                """"isUpdate":false,"status":"someStatusFromALaterServer","willRetry":false}"""
        )
        assertEquals(TransferStatus.Unknown, result.status)
    }

    @Test
    fun aRefusalOrAnUnknownStatus_hasFailed() {
        assertTrue(TransferStatus.RecipientIdentityReturnedVersionTagMismatch.isFailed)
        assertTrue(TransferStatus.RecipientIdentityReturnedInvalidKeyHeader.isFailed)
        assertTrue(TransferStatus.RecipientIdentityReturnedSealedToUnknownKey.isFailed)
        assertTrue(TransferStatus.Unknown.isFailed)
    }

    @Test
    fun aCopyTheRecipientDeleted_hasNotFailed() {
        assertFalse(TransferStatus.RecipientIdentityReturnedFileDeleted.isFailed)
    }
}
