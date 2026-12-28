package id.homebase.chat.services

import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
import id.homebase.api.client.drives.files.TransferStatus
import id.homebase.resources.MR
import id.homebase.resources.error_recipient_key_unavailable
import id.homebase.resources.error_access_denied
import id.homebase.resources.error_delivery_failed
import id.homebase.resources.error_recipient_storage_full
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Per-recipient status in Message Info: an entry still in the sender's outbox is still trying, whatever the last
 * attempt said, and a recipient out of storage is shown as waiting for room rather than failed.
 */
class RecipientDeliveryStatusTest {

    @Test
    fun outOfStorageInOutbox_isSendingAndSaysWhy() {
        val entry = entry(TransferStatus.RecipientIdentityOutOfStorage, isInOutbox = true)
        assertEquals(ChatDeliveryStatus.Sending, entry.toChatDeliveryStatus())
        assertEquals(MR.string.error_recipient_storage_full, entry.latestTransferStatus.toErrorDetailRes())
    }

    @Test
    fun sentAgain_saysNothingOfHowTheSendBeforeEnded() {
        assertEquals(null, entry(TransferStatus.RecipientIdentityReturnedAccessDenied, isInOutbox = true).toErrorDetailRes())
        assertEquals(MR.string.error_access_denied, entry(TransferStatus.RecipientIdentityReturnedAccessDenied, isInOutbox = false).toErrorDetailRes())
        assertEquals(MR.string.error_recipient_storage_full, entry(TransferStatus.RecipientIdentityOutOfStorage, isInOutbox = true).toErrorDetailRes())
    }

    @Test
    fun retryableErrorStillInOutbox_isSending() {
        assertEquals(ChatDeliveryStatus.Sending,
            entry(TransferStatus.RecipientIdentityReturnedServerError, isInOutbox = true).toChatDeliveryStatus())
    }

    @Test
    fun errorOutOfTheOutbox_isFailed() {
        for (status in listOf(
            TransferStatus.RecipientIdentityReturnedServerError,
            TransferStatus.RecipientIdentityReturnedVersionTagMismatch,
            TransferStatus.RecipientIdentityReturnedInvalidKeyHeader,
            TransferStatus.RecipientIdentityReturnedSealedToUnknownKey,
        )) {
            val entry = entry(status, isInOutbox = false)
            assertEquals(ChatDeliveryStatus.Failed, entry.toChatDeliveryStatus(), "$status")
            assertEquals(MR.string.error_delivery_failed, entry.latestTransferStatus.toErrorDetailRes(), "$status")
        }
    }

    @Test
    fun theirServerGaveNoKeys_isFailedAndSaysTheyDidNotAnswer() {
        val entry = entry(TransferStatus.RecipientKeysUnavailable, isInOutbox = false)
        assertEquals(ChatDeliveryStatus.Failed, entry.toChatDeliveryStatus())
        assertEquals(MR.string.error_recipient_key_unavailable, entry.latestTransferStatus.toErrorDetailRes())
    }

    @Test
    fun aStatusFromANewerServer_isFailedOutOfTheOutboxAndSendingInIt_withNoReason() {
        assertEquals(ChatDeliveryStatus.Failed, entry(TransferStatus.Unknown, isInOutbox = false).toChatDeliveryStatus())
        assertEquals(ChatDeliveryStatus.Sending, entry(TransferStatus.Unknown, isInOutbox = true).toChatDeliveryStatus())
        assertEquals(null, TransferStatus.Unknown.toErrorDetailRes())
    }

    @Test
    fun aCopyTheRecipientDeleted_looksDelivered() {
        val entry = entry(TransferStatus.RecipientIdentityReturnedFileDeleted, isInOutbox = false)
        assertEquals(ChatDeliveryStatus.Delivered, entry.toChatDeliveryStatus())
        assertEquals(null, entry.latestTransferStatus.toErrorDetailRes())
        assertEquals(ChatDeliveryStatus.Read, entry.copy(isReadByRecipient = true).toChatDeliveryStatus())
        assertEquals(ChatDeliveryStatus.Delivered, entry.copy(isInOutbox = true).toChatDeliveryStatus())
    }

    private fun entry(status: TransferStatus, isInOutbox: Boolean) = RecipientTransferHistoryEntry(
        recipient = "frodo.dotyou.cloud",
        lastUpdated = 0,
        latestTransferStatus = status,
        isInOutbox = isInOutbox,
    )
}
