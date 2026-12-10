package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.ReplyPreview
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.toImmutableList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentViewerTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val hashA = Uuid.random()
    private val noon = Instant.parse("2026-11-14T12:00:00Z")
    private var minute = 0

    private fun message(
        author: OdinId?,
        payloads: List<PayloadDescriptor>? = null,
        content: MessageContent? = null,
        replyTo: Uuid? = null,
        deleted: Boolean = false,
        hidden: Boolean = false,
    ): MessageUiModel {
        val at = noon + (minute++).minutes
        return MessageUiModel(
            id = Uuid.random(),
            globalTransitId = null,
            fileId = Uuid.random(),
            conversationId = Uuid.NIL,
            content = "",
            userDate = at,
            modified = null,
            created = at,
            originalAuthor = author,
            sender = author,
            displayName = "",
            isPendingSend = false,
            versionTag = Uuid.NIL,
            messageAppData = MessageAppData(
                replyPreview = replyTo?.let { ReplyPreview(replyUniqueId = it, authorOdinId = "", message = "") },
            ),
            reactionPreview = null,
            previewThumbnail = null,
            payloads = payloads?.toImmutableList(),
            keyHeader = KeyHeader.empty(),
            hasMore = false,
            isDeleted = deleted,
            isMomentHidden = hidden,
            messageContent = content,
            dataType = if (content is MessageContent.Moment) ChatProtocol.ChatMomentMessageDataType else 0,
        )
    }

    private fun photos(author: OdinId?) = message(author, listOf(PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg")))

    private fun shared(author: OdinId?, retracted: Boolean? = null, hidden: Boolean = false) = message(
        author, listOf(PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg")),
        content = MessageContent.Moment(MomentDescriptor.shared("Temple", mapOf("chat_web0" to hashA)).copy(retracted = retracted)),
        hidden = hidden,
    )

    private fun mark(author: OdinId?, target: MessageUiModel, hidden: Boolean = false) =
        message(author, content = MessageContent.Moment(MomentDescriptor.marking(target, null)), hidden = hidden)

    private fun stream(vararg moments: MessageUiModel, targets: List<MessageUiModel> = emptyList()): List<ChatMoment> =
        targets.associateBy { it.id }.let { byId ->
            resolveMoments(moments.toList(), byId, retractionsIn(moments.toList(), byId, me), leaveOutHidden = true)
        }

    @Test
    fun aSharedMoment_showsItsOwnPhotos() {
        val annas = shared(anna)
        val moment = stream(annas).single()
        assertFalse(moment.isMarked)
        assertSame(annas, moment.message)
        assertSame(annas, moment.source)
        assertEquals(annas.id, moment.momentMessageId)
        assertEquals(listOf("chat_web0"), moment.payloads.map { it.key })
    }

    @Test
    fun aMark_showsTheMarkedMessage() {
        val annas = photos(anna)
        val bens = mark(ben, annas)
        val moment = stream(bens, targets = listOf(annas)).single()
        assertTrue(moment.isMarked)
        assertSame(bens, moment.message)
        assertSame(annas, moment.source)
        assertEquals(anna, moment.source.postedBy(me))
        assertEquals(ben, moment.message.postedBy(me))
    }

    @Test
    fun retractedAndHiddenMoments_areNotInTheViewer() {
        val annas = photos(anna)
        assertEquals(emptyList(), stream(shared(anna, retracted = true)))
        assertEquals(emptyList(), stream(shared(anna, hidden = true)))
        assertEquals(emptyList(), stream(mark(ben, annas, hidden = true), targets = listOf(annas)))
    }

    @Test
    fun mySharedMoment_isRetracted_andSomeoneElsesIsHidden() {
        assertEquals(MomentViewerRemoval.RetractShare, stream(shared(null)).single().viewerRemoval(me))
        assertEquals(MomentViewerRemoval.Hide, stream(shared(anna)).single().viewerRemoval(me))
    }

    @Test
    fun myMark_isDeleted_aMarkOfMyPhotoIsRetracted_andAnyOtherMarkIsHidden() {
        val annas = photos(anna)
        val mine = photos(null)
        assertEquals(MomentViewerRemoval.DeleteMark, stream(mark(null, annas), targets = listOf(annas)).single().viewerRemoval(me))
        assertEquals(MomentViewerRemoval.RetractMark, stream(mark(ben, mine), targets = listOf(mine)).single().viewerRemoval(me))
        assertEquals(MomentViewerRemoval.Hide, stream(mark(ben, annas), targets = listOf(annas)).single().viewerRemoval(me))
        assertFalse(MomentViewerRemoval.Hide.forEveryone)
    }

    @Test
    fun replies_areGroupedByTheMessageTheyQuote_notDeleted_andBeforeTheExit() {
        val annas = photos(anna)
        val bens = photos(ben)
        val reply = message(ben, replyTo = annas.id)
        val deleted = message(ben, replyTo = annas.id, deleted = true)
        val elsewhere = message(ben, replyTo = Uuid.random())
        val toBen = message(anna, replyTo = bens.id)
        val plain = message(ben)
        val afterExit = message(ben, replyTo = annas.id)
        val messages = listOf(afterExit, plain, toBen, elsewhere, deleted, reply, bens, annas)
        val ids = setOf(annas.id, bens.id)
        assertEquals(mapOf(annas.id to listOf(afterExit, reply), bens.id to listOf(toBen)), repliesIn(messages, ids, exitedAt = null))
        assertEquals(mapOf(annas.id to listOf(reply), bens.id to listOf(toBen)), repliesIn(messages, ids, exitedAt = plain.userDate))
    }
}
