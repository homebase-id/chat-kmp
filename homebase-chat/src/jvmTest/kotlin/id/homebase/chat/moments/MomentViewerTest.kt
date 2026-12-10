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
    fun aSharedMoment_showsItsOwnPhotos_andIsShownInChatAtItsStatusLine() {
        val annas = shared(anna)
        val moment = stream(annas).single()
        assertFalse(moment.isMarked)
        assertSame(annas, moment.message)
        assertSame(annas, moment.source)
        assertEquals(annas.id, moment.shownInChatAt)
        assertEquals(listOf("chat_web0"), moment.payloads.map { it.key })
    }

    @Test
    fun aMark_showsTheMarkedMessage_andIsShownInChatThere() {
        val annas = photos(anna)
        val bens = mark(ben, annas)
        val moment = stream(bens, targets = listOf(annas)).single()
        assertTrue(moment.isMarked)
        assertSame(bens, moment.message)
        assertSame(annas, moment.source)
        assertEquals(annas.id, moment.shownInChatAt)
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
    fun theRepliesOfAMessage_areThoseQuotingIt_notDeleted_andBeforeTheExit() {
        val annas = photos(anna)
        val reply = message(ben, replyTo = annas.id)
        val deleted = message(ben, replyTo = annas.id, deleted = true)
        val elsewhere = message(ben, replyTo = Uuid.random())
        val plain = message(ben)
        val afterExit = message(ben, replyTo = annas.id)
        val messages = listOf(afterExit, plain, elsewhere, deleted, reply, annas)
        assertEquals(listOf(afterExit, reply), repliesIn(messages, annas.id, exitedAt = null))
        assertEquals(listOf(reply), repliesIn(messages, annas.id, exitedAt = plain.userDate))
    }
}
