package id.homebase.core.ui.screens.moments.widget

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.Base64Bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull

class MomentInlineVideoTileKeyHeaderTest {

    private val encryptedKey = KeyHeader.newRandom16()

    private fun buildPerPayloadKeyHeader(
        payload: PayloadDescriptor,
        keyHeader: KeyHeader,
        isEncrypted: Boolean,
    ): KeyHeader? {
        val payloadIv = payload.iv?.bytes
        if (payloadIv == null && isEncrypted) return null
        return payloadIv?.let { KeyHeader(iv = it, aesKey = keyHeader.aesKey) }
            ?: KeyHeader.empty()
    }

    @Test
    fun publicVideoWithNoIv_buildsEmptyKeyHeader() {
        val payload = PayloadDescriptor(key = "vid0", contentType = "video/mp4", iv = null)
        val result = buildPerPayloadKeyHeader(payload, encryptedKey, isEncrypted = false)
        assertNotNull(result)
        assertContentEquals(ByteArray(16) { 0 }, result.iv)
    }

    @Test
    fun encryptedVideoWithIv_buildsKeyHeaderFromPayloadIv() {
        val iv = ByteArray(16) { (it + 1).toByte() }
        val payload = PayloadDescriptor(
            key = "vid0",
            contentType = "video/mp4",
            iv = Base64Bytes(iv),
        )
        val result = buildPerPayloadKeyHeader(payload, encryptedKey, isEncrypted = true)
        assertNotNull(result)
        assertContentEquals(iv, result.iv)
    }

    @Test
    fun encryptedVideoWithNoIv_returnsNull() {
        val payload = PayloadDescriptor(key = "vid0", contentType = "video/mp4", iv = null)
        val result = buildPerPayloadKeyHeader(payload, encryptedKey, isEncrypted = true)
        assert(result == null)
    }
}
