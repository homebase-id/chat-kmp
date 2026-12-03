@file:OptIn(ExperimentalUuidApi::class, ExperimentalEncodingApi::class)

package id.homebase.core.ui.screens.vault

import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.SecureByteArray
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.screens.vault.model.cardThumbnailData
import id.homebase.core.ui.screens.vault.model.imageDataFor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Unit tests for [imageDataFor] — the single source of truth that the Vault
 * grid thumbnail, the press-time prefetch, and the fullscreen viewer all use to
 * build a [id.homebase.core.image.HomebaseImageData]. Pins the
 * null-on-missing-IV contract and the identity-field + KeyHeader mapping so the
 * three call sites cannot drift apart and miss each other's Coil / byte-cache
 * entries (whose keys derive from drive/file/payload/lastModified).
 */
class VaultEntryImageDataTest {

    private val aesKey = SecureByteArray(ByteArray(16) { 7 })

    private fun vaultEntry(
        driveId: Uuid = Uuid.random(),
        fileId: Uuid = Uuid.random(),
        isEncrypted: Boolean = true,
        contentType: String = "image/jpeg",
        payloadDescriptors: List<PayloadDescriptor> = emptyList(),
    ): VaultEntry = VaultEntry(
        fileId = fileId,
        uniqueId = fileId,
        driveId = driveId,
        fileName = "photo.jpg",
        contentType = contentType,
        sizeBytes = 1024L,
        createdAt = 1_700_000_000_000L,
        previewThumbnail = null,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = aesKey),
        isEncrypted = isEncrypted,
        versionTag = null,
        payloadDescriptors = payloadDescriptors,
    )

    @Test
    fun `maps identity fields and decodes the iv into the key header`() {
        val ivBytes = ByteArray(16) { it.toByte() }
        val entry = vaultEntry()
        val descriptor = PayloadDescriptor(
            key = "vlt_pg_00",
            contentType = "image/jpeg",
            iv = Base64Bytes(ivBytes),
            lastModified = 42L,
        )

        val data = assertNotNull(entry.imageDataFor(descriptor, loadFullPayload = true))

        assertEquals(entry.driveId, data.driveId)
        assertEquals(entry.fileId, data.fileId)
        assertEquals("vlt_pg_00", data.payloadKey)
        assertEquals(42L, data.lastModified)
        assertTrue(data.isEncrypted)
        assertTrue(data.loadFullPayload)
        assertTrue(ivBytes contentEquals data.keyHeader.iv)
        // The entry's AES key is reused as-is (passed through, not rebuilt).
        assertSame(entry.keyHeader.aesKey, data.keyHeader.aesKey)
    }

    @Test
    fun `passes through preview thumbnail and requested size for the thumbnail variant`() {
        val entry = vaultEntry()
        val thumb = EmbeddedThumb(
            pixelWidth = 10,
            pixelHeight = 10,
            contentType = "image/jpeg",
            content = Base64Bytes(byteArrayOf(1)),
        )
        val descriptor = PayloadDescriptor(
            key = "k",
            contentType = "image/jpeg",
            iv = Base64Bytes(ByteArray(16)),
        )

        val data = assertNotNull(
            entry.imageDataFor(
                descriptor,
                loadFullPayload = false,
                previewThumbnail = thumb,
            )
        )

        assertFalse(data.loadFullPayload)
        assertEquals(thumb, data.previewThumbnail)
    }

    @Test
    fun `returns null when the descriptor has no iv`() {
        val entry = vaultEntry()
        val descriptor = PayloadDescriptor(key = "k", contentType = "image/jpeg", iv = null)

        assertNull(entry.imageDataFor(descriptor, loadFullPayload = true))
    }

    @Test
    fun `threads the descriptor content type as the payload content type`() {
        // A GIF's preview thumbnail is a tiny WebP, so the only way the loader
        // can tell it is a thumbless format is the real payload content type
        // carried here. Without it the grid thumbnail request would chase a
        // server thumbnail that was never generated for a GIF (NotFound).
        val entry = vaultEntry()
        val descriptor = PayloadDescriptor(
            key = "vlt_pg_00",
            contentType = "image/gif",
            iv = Base64Bytes(ByteArray(16)),
        )

        val data = assertNotNull(entry.imageDataFor(descriptor, loadFullPayload = false))

        assertEquals("image/gif", data.payloadContentType)
        // effectiveContentType prefers the payload type over the (absent) preview.
        assertEquals("image/gif", data.effectiveContentType)
    }

    private fun descriptor(type: String) = PayloadDescriptor(
        key = "vlt_pg_00",
        contentType = type,
        iv = Base64Bytes(ByteArray(16)),
        thumbnails = listOf(ThumbnailDescriptor(pixelWidth = 320, pixelHeight = 180, contentType = "image/webp")),
    )

    @Test
    fun `a video entry with thumbnails builds the card thumbnail data`() {
        val entry = vaultEntry(contentType = "video/mp4", payloadDescriptors = listOf(descriptor("video/mp4")))

        val data = assertNotNull(entry.cardThumbnailData())

        assertFalse(data.loadFullPayload)
        assertEquals(1, data.availableThumbSizes.size)
    }

    @Test
    fun `an image and a pdf build card thumbnail data too`() {
        assertNotNull(vaultEntry(contentType = "image/jpeg", payloadDescriptors = listOf(descriptor("image/jpeg"))).cardThumbnailData())
        assertNotNull(vaultEntry(contentType = "application/pdf", payloadDescriptors = listOf(descriptor("application/pdf"))).cardThumbnailData())
    }

    @Test
    fun `a video entry without thumbnails falls back to the file icon`() {
        val bare = descriptor("video/mp4").copy(thumbnails = null)
        assertNull(vaultEntry(contentType = "video/mp4", payloadDescriptors = listOf(bare)).cardThumbnailData())
    }

    @Test
    fun `a text entry has no card thumbnail data`() {
        assertNull(vaultEntry(contentType = "text/plain", payloadDescriptors = listOf(descriptor("text/plain"))).cardThumbnailData())
    }
}
