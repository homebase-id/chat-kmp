package id.homebase.api.client.drives.upload

import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.test.Test
import kotlin.test.assertEquals

class TransferUploadStatusTest {

    private fun decode(status: String) = OdinSystemSerializer.json.decodeFromString<Map<String, TransferUploadStatus>>(
        """{"frodo.dotyou.cloud":"$status"}"""
    ).getValue("frodo.dotyou.cloud")

    @Test
    fun serverStatusesDecode_andAnUnknownOneIsEnqueued() {
        assertEquals(TransferUploadStatus.Enqueued, decode("enqueued"))
        assertEquals(TransferUploadStatus.EnqueuedFailed, decode("enqueuedFailed"))
        assertEquals(TransferUploadStatus.Enqueued, decode("someStatusFromALaterServer"))
    }

    @Test
    fun everyStatusReadsBackAsWritten() {
        for (status in TransferUploadStatus.entries) {
            assertEquals(status, OdinSystemSerializer.json.decodeFromString<TransferUploadStatus>(OdinSystemSerializer.json.encodeToString(status)))
        }
    }
}
