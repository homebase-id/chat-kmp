package id.homebase.chat.widget

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.conversationsettings.SharedMediaItem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid

class SharedMediaVideoTest {

    private val driveId = Uuid.random()
    private val aesKey = SecureByteArray(ByteArray(16) { 5 })
    private val payloadIv = ByteArray(16) { 7 }

    private fun item(contentType: String, iv: ByteArray? = payloadIv) = SharedMediaItem(
        fileId = Uuid.random(),
        messageId = Uuid.random(),
        payload = PayloadDescriptor(key = "chat_web0", contentType = contentType, iv = iv?.let(::Base64Bytes)),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = aesKey),
        previewThumbnail = null,
        isSticker = false,
        date = Instant.fromEpochMilliseconds(1_764_000_000_000),
    )

    @Test
    fun aVideoOpensInThePlayerReadWithItsPayloadsOwnIv() {
        val video = item("video/mp4")

        val data = assertNotNull(video.videoPlayerData(driveId, "Media"))
        assertEquals(video.fileId, data.fileId)
        assertEquals(driveId, data.driveId)
        assertEquals("chat_web0", data.payloadKey)
        assertContentEquals(payloadIv, data.keyHeader.iv)
        assertEquals(aesKey, data.keyHeader.aesKey)
        assertEquals(video.messageId, data.messageId, "Share and Go to message act on the message holding it")
        assertEquals(video.date, data.userDate)
    }

    @Test
    fun aPhotoStaysInThePhotoViewer() {
        assertNull(item("image/jpeg").videoPlayerData(driveId, "Media"))
    }

    @Test
    fun aVideoNotYetUploadedStaysInThePhotoViewersPendingState() {
        assertNull(item("video/mp4", iv = null).videoPlayerData(driveId, "Media"))
    }
}
