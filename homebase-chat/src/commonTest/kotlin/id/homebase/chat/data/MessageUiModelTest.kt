package id.homebase.chat.data

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.XorIdUtil
import id.homebase.chat.services.content.ActionPolicy
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.viewonce.ViewOnceDescriptor
import kotlin.test.Test
import kotlinx.collections.immutable.toImmutableList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MessageUiModelTest {

    private val self = OdinId("frodo.test")
    private val alice = OdinId("alice.test")
    private val carol = OdinId("carol.test")

    @Test
    fun isOneToOne_regularOneToOne_isTrue() {
        val msg = message(
            sender = alice,
            originalAuthor = alice,
            conversationId = XorIdUtil.getNewXorId(self.domainName, alice.domainName),
        )
        assertTrue(msg.isOneToOne(self))
    }

    @Test
    fun isOneToOne_forwardedOneToOne_usesSenderNotOriginalAuthor() {
        // Alice forwarded carol's content to self in the (self, alice) 1:1.
        // sender = alice (counterparty); originalAuthor = carol (content origin).
        val msg = message(
            sender = alice,
            originalAuthor = carol,
            conversationId = XorIdUtil.getNewXorId(self.domainName, alice.domainName),
        )
        assertTrue(msg.isOneToOne(self), "forwarded 1:1 must classify by sender, not originalAuthor")
    }

    @Test
    fun blockingFromAForwardInAOneToOneMeansWhoSentIt() {
        val forward = message(sender = alice, originalAuthor = carol, conversationId = Uuid.random())
        assertEquals(alice, forward.blockTarget(isGroupConversation = false))
        assertEquals(carol, forward.blockTarget(isGroupConversation = true))
    }

    @Test
    fun isOneToOne_groupRandomGroupId_isFalse() {
        val msg = message(
            sender = alice,
            originalAuthor = alice,
            conversationId = Uuid.random(),
        )
        assertFalse(msg.isOneToOne(self))
    }

    @Test
    fun isOneToOne_senderNull_isFalse() {
        val msg = message(
            sender = null,
            originalAuthor = alice,
            conversationId = XorIdUtil.getNewXorId(self.domainName, alice.domainName),
        )
        assertFalse(msg.isOneToOne(self))
    }

    private fun payload(sticker: Boolean) = PayloadDescriptor(
        key = "pld_key01",
        contentType = "image/png",
        descriptorContent = if (sticker) """{"isSticker":true}""" else null,
    )

    @Test
    fun soloStickerPayload_usesStickerPolicy() {
        val msg = message(alice, alice, Uuid.random(), content = "", payloads = listOf(payload(true)))
        assertEquals("pld_key01", msg.stickerPayloadKey)
        assertEquals(ActionPolicy.Sticker, msg.actionPolicy)
        assertFalse(ActionPolicy.Sticker.allowEdit || ActionPolicy.Sticker.allowCopy || ActionPolicy.Sticker.allowShare)
        assertTrue(ActionPolicy.Sticker.allowReply && ActionPolicy.Sticker.allowForward && ActionPolicy.Sticker.allowInlineReactions)
    }

    @Test
    fun captionedImageOrSticker_keepsStandardPolicy() {
        val captionedImage = message(alice, alice, Uuid.random(), content = "hi", payloads = listOf(payload(false)))
        val captionedSticker = message(alice, alice, Uuid.random(), content = "hi", payloads = listOf(payload(true)))
        assertEquals(ActionPolicy.Standard, captionedImage.actionPolicy)
        assertEquals(ActionPolicy.Standard, captionedSticker.actionPolicy)
    }

    @Test
    fun voiceNote_offersNoCopyOrEdit() {
        val voiceNote = message(
            alice, alice, Uuid.random(), content = "",
            payloads = listOf(PayloadDescriptor(key = "pld_voice1", contentType = "audio/mp4")),
        )
        val policy = voiceNote.actionPolicy
        assertFalse(policy.allowCopy || policy.allowEdit)
        assertFalse(voiceNote.isEditableBy(alice))
        assertTrue(policy.allowReply && policy.allowForward && policy.allowShare && policy.allowInlineReactions)
    }

    @Test
    fun captionlessImage_offersNoCopyButKeepsEditToAddACaption() {
        val plainImage = message(alice, alice, Uuid.random(), content = "", payloads = listOf(payload(false)))
        assertFalse(plainImage.actionPolicy.allowCopy)
        assertTrue(plainImage.isEditableBy(alice))
    }

    @Test
    fun linkPreviewImage_isNotOfferedForCopyImage() {
        val link = PayloadDescriptor(key = ChatProtocol.PAYLOAD_KEY_LINKS, contentType = "image/jpeg")
        val linkOnly = message(alice, alice, Uuid.random(), payloads = listOf(link))
        val photoAndLink = message(alice, alice, Uuid.random(), payloads = listOf(payload(false), link))
        assertEquals(null, linkOnly.copyImageTarget(null))
        assertEquals("pld_key01", photoAndLink.copyImageTarget(null))
    }

    @Test
    fun viewOnceWithStickerPayload_isNotASticker() {
        val msg = message(
            alice, alice, Uuid.random(), content = "", payloads = listOf(payload(true)),
            messageContent = MessageContent.ViewOnce(ViewOnceDescriptor(kind = ViewOnceDescriptor.KIND_IMAGE)),
        )
        assertEquals(null, msg.stickerPayloadKey)
        assertEquals(msg.messageContent?.actions, msg.actionPolicy)
    }

    private fun message(
        sender: OdinId?,
        originalAuthor: OdinId?,
        conversationId: Uuid,
        content: String = "x",
        payloads: List<PayloadDescriptor>? = null,
        messageContent: MessageContent? = null,
    ): MessageUiModel = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = conversationId,
        content = content,
        userDate = Instant.fromEpochMilliseconds(0),
        modified = null,
        created = Instant.fromEpochMilliseconds(0),
        originalAuthor = originalAuthor,
        sender = sender,
        displayName = "",
        messageAppData = MessageAppData(),
        reactionPreview = null,
        previewThumbnail = null,
        payloads = payloads?.toImmutableList(),
        keyHeader = KeyHeader(
            iv = ByteArray(16),
            aesKey = SecureByteArray(ByteArray(16)),
        ),
        versionTag = Uuid.random(),
        isPendingSend = false,
        hasMore = false,
        messageContent = messageContent,
    )
}
