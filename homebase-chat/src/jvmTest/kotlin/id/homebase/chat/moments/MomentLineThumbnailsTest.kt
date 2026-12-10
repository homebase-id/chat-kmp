package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.conversationlist.withMomentThumbnails
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.toImmutableList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentLineThumbnailsTest {

    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val noon = Instant.parse("2026-11-14T12:00:00Z")
    private var minute = 0

    private fun message(
        author: OdinId,
        content: MessageContent? = null,
        vararg keys: String,
        appData: MessageAppData = MessageAppData(),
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
            displayName = author.domainName,
            localReadTimestamp = null,
            isDeleted = false,
            isPendingSend = false,
            versionTag = Uuid.NIL,
            messageAppData = appData,
            reactionPreview = null,
            previewThumbnail = null,
            payloads = keys.map { PayloadDescriptor(key = it, contentType = "image/jpeg") }.toImmutableList(),
            keyHeader = KeyHeader.empty(),
            hasMore = false,
            isStatusMessage = false,
            messageContent = content,
            dataType = if (content is MessageContent.Moment) ChatProtocol.ChatMomentMessageDataType else 0,
        )
    }

    private fun moment(author: OdinId, descriptor: MomentDescriptor, vararg keys: String) =
        message(author, MessageContent.Moment(descriptor), *keys)

    private fun shared(vararg keys: String) = moment(anna, MomentDescriptor.shared("", emptyMap()), *keys)

    private fun thumbnails(all: List<MessageUiModel>, targets: List<MessageUiModel> = emptyList()): Map<Uuid, MomentThumbnail> {
        val byId = (all + targets).associateBy { it.id }
        return momentThumbnails(all, targets.associateBy { it.id }, honouredRetractions(all, byId::get, self = null))
    }

    @Test
    fun aSharedMoment_showsItsOwnPayload() {
        val moment = shared("chat_web0", "chat_web1")

        val thumbnail = thumbnails(listOf(moment)).getValue(moment.id)
        assertEquals(moment.id, thumbnail.source.id)
        assertEquals("chat_web0", thumbnail.payload.key)
    }

    @Test
    fun aMark_showsItsTargetsChosenPhoto() {
        val target = message(anna, null, "chat_web0", "chat_web1")
        val mark = moment(ben, MomentDescriptor(target = target.id, keys = listOf("chat_web1")))

        val thumbnail = thumbnails(listOf(mark), listOf(target)).getValue(mark.id)
        assertEquals(target.id, thumbnail.source.id)
        assertEquals("chat_web1", thumbnail.payload.key)
    }

    @Test
    fun aRetractedShare_showsNothing() {
        val moment = moment(anna, MomentDescriptor.shared("", emptyMap()).copy(retracted = true), "chat_web0")

        assertNull(thumbnails(listOf(moment))[moment.id])
    }

    @Test
    fun aMarkRetractedByThePhotosOwner_showsNothing() {
        val target = message(anna, null, "chat_web0")
        val mark = moment(ben, MomentDescriptor(target = target.id))
        val retraction = moment(anna, MomentDescriptor.retracting(mark.id, null))

        assertNull(thumbnails(listOf(mark, retraction), listOf(target))[mark.id])
    }

    @Test
    fun aMarkWhoseTargetIsGone_showsNothing() {
        val mark = moment(ben, MomentDescriptor(target = Uuid.random()))

        assertNull(thumbnails(listOf(mark))[mark.id])
    }

    @Test
    fun aLaterMarkOfAPhotoAnEarlierMomentHolds_keepsItsThumbnail() {
        val hash = Uuid.random()
        val target = message(anna, null, "chat_web0", appData = MessageAppData(version = 1, sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web0" to hash))))
        val first = moment(anna, MomentDescriptor(target = target.id))
        val again = moment(ben, MomentDescriptor(target = target.id))
        val targets = mapOf(target.id to target)

        assertEquals(listOf(first.id), resolveMoments(listOf(first, again), targets).map { it.momentMessageId })
        assertEquals("chat_web0", thumbnails(listOf(first, again), listOf(target)).getValue(again.id).payload.key)
    }

    @Test
    fun aGroupedLine_showsUpToThreeNewestFirst() {
        val ids = (1..4).map { shared("chat_web0") }
        val gone = moment(anna, MomentDescriptor.shared("", emptyMap()).copy(retracted = true), "chat_web0")
        val all = ids + gone
        val line = MessageListContentModel.Moment(all.map { it.id }, anna, "Anna", false, noon)

        val shown = listOf(line).withMomentThumbnails(thumbnails(all)).single() as MessageListContentModel.Moment

        assertEquals(listOf(ids[3].id, ids[2].id, ids[1].id), shown.thumbnails.map { it.source.id })
    }

    @Test
    fun aLineOfMomentsWithoutImages_showsNone() {
        val line = MessageListContentModel.Moment(listOf(Uuid.random()), anna, "Anna", false, noon)

        assertTrue((listOf(line).withMomentThumbnails(emptyMap()).single() as MessageListContentModel.Moment).thumbnails.isEmpty())
    }
}
