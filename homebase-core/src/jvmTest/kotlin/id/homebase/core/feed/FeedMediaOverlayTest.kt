package id.homebase.core.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.core.config.FEED_APP
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.chat.widget.preview.FilePreviewKind
import id.homebase.core.ui.screens.feed.widget.feedFilePreviewKind
import id.homebase.core.ui.screens.feed.widget.feedMediaOverlay
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class FeedMediaOverlayTest {

    private val channelDrive = Uuid.random()
    private val author = OdinId("frodo.homebase.id")

    private fun mediaPayload(index: Int, contentType: String = "image/jpeg") = PayloadDescriptor(
        key = FeedProtocol.mediaPayloadKey(index),
        contentType = contentType,
    )

    // js-lib names its media payloads pst_mdi0, pst_mdi1 with no zero padding.
    private fun jsLibPdf(index: Int) = PayloadDescriptor(
        key = "${FeedProtocol.MediaPayloadKeyPrefix}$index",
        contentType = "application/pdf",
    )

    private fun post(
        payloads: List<PayloadDescriptor>,
        senderOdinId: OdinId? = null,
        globalTransitId: Uuid? = null,
        channelId: String = channelDrive.toString(),
        isEncrypted: Boolean = false,
    ) = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = globalTransitId,
        driveId = Uuid.random(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16) { 5 })),
        payloads = payloads,
        caption = "a caption",
        type = PostType.Media,
        channelId = channelId,
        slug = "",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = senderOdinId,
        originalAuthor = null,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = isEncrypted,
        acl = null,
    )

    @Test
    fun ownPublicPost_isFlaggedUnencryptedAndReadsLocally() {
        val item = post(listOf(mediaPayload(0)), isEncrypted = false)

        val overlay = assertIs<FullScreenOverlay.ViewMessageData>(feedMediaOverlay(item, 0, "Frodo"))
        assertEquals(false, overlay.isEncrypted)
        assertNull(overlay.peer, "our own post's bytes are local")
        assertEquals(item.driveId, overlay.driveId)
    }

    @Test
    fun ownEncryptedPost_keepsTheEncryptedFlag() {
        val item = post(listOf(mediaPayload(0)), isEncrypted = true)

        val overlay = assertIs<FullScreenOverlay.ViewMessageData>(feedMediaOverlay(item, 0, "Frodo"))
        assertEquals(true, overlay.isEncrypted)
    }

    @Test
    fun peerPost_carriesTheAuthorAndTransitIdSoTheReadGoesOverPeer() {
        val gtid = Uuid.random()
        val item = post(
            payloads = listOf(mediaPayload(0), mediaPayload(1)),
            senderOdinId = author,
            globalTransitId = gtid,
        )

        val overlay = assertIs<FullScreenOverlay.ViewMessageData>(feedMediaOverlay(item, 1, "Frodo"))
        assertEquals(PeerFileRef(author, gtid, FEED_APP.slug), overlay.peer)
        // The peer read addresses the author's CHANNEL drive, not our feed drive.
        assertEquals(channelDrive, overlay.driveId)
        assertEquals(FeedProtocol.mediaPayloadKey(1), overlay.selectedPayloadKey)
        assertEquals(2, overlay.payloads.size, "the whole media list travels so the pager can swipe")
    }

    @Test
    fun peerPostWithUnparseableChannel_staysLocalWithNoPeerFields() {
        val item = post(
            payloads = listOf(mediaPayload(0)),
            senderOdinId = author,
            globalTransitId = Uuid.random(),
            channelId = "not-a-uuid",
        )

        val overlay = assertIs<FullScreenOverlay.ViewMessageData>(feedMediaOverlay(item, 0, "Frodo"))
        assertNull(overlay.peer, "without a channel drive there is nothing to address over peer")
        assertEquals(item.driveId, overlay.driveId)
    }

    @Test
    fun videoPayload_routesToThePlayerWithTheEncryptionFlag() {
        val item = post(listOf(mediaPayload(0, contentType = "video/mp4")), isEncrypted = false)

        val overlay = assertIs<FullScreenOverlay.VideoPlayerData>(feedMediaOverlay(item, 0, "Frodo"))
        assertEquals(false, overlay.isEncrypted)
        assertEquals(FeedProtocol.mediaPayloadKey(0), overlay.payloadKey)
    }

    @Test
    fun aVideoAmongOthersOpensInTheViewerThatPagesThemAll() {
        val item = post(List(6) { mediaPayload(it, contentType = "video/mp4") }, isEncrypted = false)

        val overlay = assertIs<FullScreenOverlay.ViewMessageData>(feedMediaOverlay(item, 3, "Frodo"))
        assertEquals(FeedProtocol.mediaPayloadKey(3), overlay.selectedPayloadKey)
        assertEquals(item.payloads, overlay.payloads)
    }

    @Test
    fun aVideoBesideAnAudioFileOpensAlone() {
        val item = post(listOf(mediaPayload(0, contentType = "video/mp4"), mediaPayload(1, contentType = "audio/mpeg")), isEncrypted = false)

        assertIs<FullScreenOverlay.VideoPlayerData>(feedMediaOverlay(item, 0, "Frodo"))
    }

    @Test
    fun encryptedVideo_isReadWithItsPayloadsOwnIv() {
        val payloadIv = ByteArray(16) { 7 }
        val video = mediaPayload(0, contentType = "video/mp4").copy(iv = Base64Bytes(payloadIv))
        val item = post(listOf(video), isEncrypted = true)

        val overlay = assertIs<FullScreenOverlay.VideoPlayerData>(feedMediaOverlay(item, 0, "Frodo"))
        assertContentEquals(payloadIv, overlay.keyHeader.iv)
        assertEquals(item.keyHeader.aesKey, overlay.keyHeader.aesKey)
    }

    @Test
    fun publicVideo_isReadAsPlaintextEvenWithAnIv() {
        val video = mediaPayload(0, contentType = "video/mp4").copy(iv = Base64Bytes(ByteArray(16) { 7 }))
        val item = post(listOf(video), isEncrypted = false)

        val overlay = assertIs<FullScreenOverlay.VideoPlayerData>(feedMediaOverlay(item, 0, "Frodo"))
        assertEquals(KeyHeader.empty(), overlay.keyHeader)
    }

    @Test
    fun indexPastTheEnd_yieldsNoOverlay() {
        assertNull(feedMediaOverlay(post(listOf(mediaPayload(0))), 1, "Frodo"))
    }

    @Test
    fun pdfPayload_opensTheFilePreviewNotThePhotoViewer() {
        val item = post(listOf(jsLibPdf(0), jsLibPdf(1)))

        val overlay = assertIs<FullScreenOverlay.FilePreviewData>(feedMediaOverlay(item, 1, "Frodo"))
        assertEquals("pst_mdi1", overlay.payloadKey)
        assertEquals(item.fileId, overlay.fileId)
        assertEquals(FilePreviewKind.Pdf, overlay.files.single().kind)
    }

    @Test
    fun mixedPost_keepsPhotosInThePhotoViewerAndSendsFilesToThePreview() {
        val item = post(listOf(mediaPayload(0), jsLibPdf(1), mediaPayload(2)))

        val photo = assertIs<FullScreenOverlay.ViewMessageData>(feedMediaOverlay(item, 2, "Frodo"))
        assertEquals(listOf(FeedProtocol.mediaPayloadKey(0), FeedProtocol.mediaPayloadKey(2)), photo.payloads.map { it.key })
        assertEquals(FeedProtocol.mediaPayloadKey(2), photo.selectedPayloadKey)

        val pdf = assertIs<FullScreenOverlay.FilePreviewData>(feedMediaOverlay(item, 1, "Frodo"))
        assertEquals("pst_mdi1", pdf.payloadKey)
    }

    @Test
    fun fileWithNoPreviewKind_hasNoViewerAndIsSavedInstead() {
        val zip = PayloadDescriptor(key = FeedProtocol.mediaPayloadKey(0), contentType = "application/zip")
        val item = post(listOf(zip))

        assertNull(feedMediaOverlay(item, 0, "Frodo"))
        assertNull(zip.feedFilePreviewKind(), "no preview kind means a tap saves the file")
        assertEquals(FilePreviewKind.Pdf, jsLibPdf(0).feedFilePreviewKind())
    }
}
