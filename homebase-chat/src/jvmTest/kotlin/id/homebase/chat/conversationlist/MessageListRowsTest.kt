package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.moments.momentsInWindow
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MessageListRowsTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val noon = Instant.parse("2026-11-14T12:00:00Z")

    private var minute = 0

    private fun message(
        author: OdinId?,
        content: MessageContent? = null,
        isStatusMessage: Boolean = false,
        isDeleted: Boolean = false,
    ): MessageUiModel = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = Uuid.NIL,
        content = "text",
        userDate = noon + (minute++).minutes,
        modified = null,
        created = noon,
        originalAuthor = author,
        sender = author,
        displayName = author?.domainName ?: "",
        localReadTimestamp = null,
        isDeleted = isDeleted,
        isPendingSend = false,
        versionTag = Uuid.NIL,
        messageAppData = MessageAppData(),
        reactionPreview = null,
        previewThumbnail = null,
        payloads = null,
        keyHeader = KeyHeader.empty(),
        hasMore = false,
        isStatusMessage = isStatusMessage,
        messageContent = content,
        dataType = if (content is MessageContent.Moment) ChatProtocol.ChatMomentMessageDataType else 0,
    )

    private fun moment(author: OdinId?) = message(author, MessageContent.Moment(MomentDescriptor.shared("", emptyMap())))

    private fun rows(messages: List<MessageUiModel>, momentsInChat: Boolean = true) =
        messageListRows(messages, momentsInChat, me, TimeZone.UTC).filterNot { it is MessageListContentModel.Section }

    @Test
    fun momentsInARowBySameSharer_collapseIntoOneLineWithCount() {
        val a1 = moment(anna)
        val a2 = moment(anna)
        val a3 = moment(anna)

        val line = rows(listOf(a3, a1, a2)).single() as MessageListContentModel.Moment
        assertEquals(listOf(a1.id, a2.id, a3.id), line.messageIds)
        assertEquals(anna, line.sharer)
        assertEquals("anna.test", line.sharerName)
        assertEquals("moment-${a1.id}", line.id)
    }

    @Test
    fun anotherMessageBetween_splitsTheRun() {
        val a1 = moment(anna)
        val text = message(ben)
        val a2 = moment(anna)

        val result = rows(listOf(a1, text, a2))
        assertEquals(3, result.size)
        assertEquals(listOf(a1.id), (result[0] as MessageListContentModel.Moment).messageIds)
        assertEquals(text.id, (result[1] as MessageListContentModel.Message).message.id)
        assertEquals(listOf(a2.id), (result[2] as MessageListContentModel.Moment).messageIds)
    }

    @Test
    fun aStatusLineBetween_splitsTheRun() {
        val result = rows(listOf(moment(anna), message(anna, isStatusMessage = true), moment(anna)))
        assertEquals(listOf("Moment", "System", "Moment"), result.map { it::class.simpleName })
    }

    @Test
    fun anotherSharer_startsANewLine() {
        val result = rows(listOf(moment(anna), moment(ben), moment(ben)))
        assertEquals(listOf(1, 2), result.map { (it as MessageListContentModel.Moment).messageIds.size })
    }

    @Test
    fun ownMoments_collapseWhetherOrNotTheEchoCarriesAnAuthor() {
        val line = rows(listOf(moment(me), moment(null))).single() as MessageListContentModel.Moment
        assertTrue(line.sharedByYou)
        assertEquals(2, line.messageIds.size)
    }

    @Test
    fun aDeletedMoment_dropsOutWithoutSplittingTheRun() {
        val a1 = moment(anna)
        val deleted = message(anna, isDeleted = true).copy(dataType = ChatProtocol.ChatMomentMessageDataType)
        val a2 = moment(anna)

        val line = rows(listOf(a1, deleted, a2)).single() as MessageListContentModel.Moment
        assertEquals(listOf(a1.id, a2.id), line.messageIds)
    }

    @Test
    fun flagOff_leavesMomentsAsBubbles() {
        val result = rows(listOf(moment(anna), moment(anna)), momentsInChat = false)
        assertTrue(result.all { it is MessageListContentModel.Message })
        assertEquals(2, result.size)
    }

    @Test
    fun aMomentThatDoesNotParse_staysABubble() {
        val broken = message(anna, MessageContent.Moment(null))
        assertTrue(rows(listOf(broken)).single() is MessageListContentModel.Message)
    }

    @Test
    fun eachDayStartsWithItsSection() {
        val all = messageListRows(listOf(moment(anna), message(ben)), momentsInChat = true, me, TimeZone.UTC)
        assertTrue(all.first() is MessageListContentModel.Section)
        assertEquals(3, all.size)
    }

    @Test
    fun aNewDay_endsTheRun() {
        val today = moment(anna)
        val tomorrow = moment(anna).copy(userDate = noon + 1.days)
        val lines = rows(listOf(today, tomorrow))
        assertEquals(listOf(listOf(today.id), listOf(tomorrow.id)), lines.map { (it as MessageListContentModel.Moment).messageIds })
    }

    @Test
    fun aMarkOfALoadedDeletedTarget_dropsOutWithoutSplittingTheRun() {
        val photo = message(ben, isDeleted = true)
        val a1 = moment(anna)
        val gone = message(anna, MessageContent.Moment(MomentDescriptor(target = photo.id)))
        val unloaded = message(anna, MessageContent.Moment(MomentDescriptor(target = Uuid.random())))

        val line = rows(listOf(photo, a1, gone, unloaded)).last() as MessageListContentModel.Moment
        assertEquals(listOf(a1.id, unloaded.id), line.messageIds)
    }

    @Test
    fun anOwnMomentStillSendingOrFailed_staysABubble() {
        val sent = moment(me)
        val pending = moment(me).copy(isPendingSend = true)
        val failed = moment(me).copy(isFailedSend = true)

        val result = rows(listOf(sent, pending, failed))
        assertEquals(listOf("Moment", "Message", "Message"), result.map { it::class.simpleName })
        assertEquals(listOf(sent.id, pending.id), rows(listOf(sent, pending.copy(isPendingSend = false)))
            .map { it as MessageListContentModel.Moment }.single().messageIds)
    }

    @Test
    fun aMomentWhoseEditIsPendingOrFailed_staysInTheLine() {
        val editing = moment(me).copy(isPendingSend = true, versionTag = Uuid.random())
        val editFailed = moment(me).copy(isFailedSend = true, versionTag = Uuid.random())

        val line = rows(listOf(editing, editFailed)).single() as MessageListContentModel.Moment
        assertEquals(listOf(editing.id, editFailed.id), line.messageIds)
    }

    @Test
    fun theLeftOutRule_isWhatAJumpChecks() {
        val photo = message(ben, isDeleted = true)
        val gone = message(anna, MessageContent.Moment(MomentDescriptor(target = photo.id)))
        val shared = moment(anna)
        val window = momentsInWindow(listOf(photo, gone, shared), me)

        assertEquals(setOf(gone.id), window.leftOut)
        assertTrue(rows(listOf(photo, gone), momentsInChat = false).any { (it as? MessageListContentModel.Message)?.message?.id == gone.id })
    }

    private fun photoMessage(author: OdinId?) = message(author).copy(
        payloads = kotlinx.collections.immutable.persistentListOf(
            PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg"),
            PayloadDescriptor(key = "chat_web1", contentType = "image/jpeg"),
        ),
    )

    private fun sharedPhoto(author: OdinId?, retracted: Boolean? = null) = message(
        author, MessageContent.Moment(MomentDescriptor.shared("Temple", emptyMap()).copy(retracted = retracted)),
    ).copy(payloads = kotlinx.collections.immutable.persistentListOf(PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg")))

    @Test
    fun aRetractedSharedMoment_isAMessageRow_withTheFlagOnOrOff() {
        val retracted = sharedPhoto(anna, retracted = true)
        assertEquals(listOf(MessageListContentModel.Message(retracted)), rows(listOf(retracted)))
        assertEquals(listOf(MessageListContentModel.Message(retracted)), rows(listOf(retracted), momentsInChat = false))
    }

    @Test
    fun aSharedMomentIHid_orItsSenderRetracted_isAMessageRowShownAsRetracted() {
        val hidden = sharedPhoto(anna).copy(isMomentHidden = true)
        val row = rows(listOf(hidden)).single() as MessageListContentModel.Message
        assertTrue((row.message.messageContent as MessageContent.Moment).descriptor!!.isRetractedShare)
        assertTrue(row.message.actionPolicy.allowReply && !row.message.actionPolicy.allowEdit)

        val annas = sharedPhoto(anna)
        val byAnna = message(anna, MessageContent.Moment(MomentDescriptor.retracting(annas.id, null)))
        assertEquals(listOf(annas.id), rows(listOf(annas, byAnna)).map { (it as MessageListContentModel.Message).message.id })
        val byBen = message(ben, MessageContent.Moment(MomentDescriptor.retracting(annas.id, null)))
        assertTrue(rows(listOf(annas, byBen)).single() is MessageListContentModel.Moment)
    }

    @Test
    fun aRetraction_neverShows_andAMarkTheOwnerRetractedOrIHid_dropsOut() {
        val photo = photoMessage(anna)
        val bensMark = message(ben, MessageContent.Moment(MomentDescriptor(target = photo.id)))
        val retraction = message(anna, MessageContent.Moment(MomentDescriptor.retracting(bensMark.id, null)))
        assertEquals(listOf(photo.id), rows(listOf(photo, bensMark, retraction)).map { (it as MessageListContentModel.Message).message.id })
        assertEquals(listOf(photo.id), rows(listOf(photo, bensMark.copy(isMomentHidden = true))).map { (it as MessageListContentModel.Message).message.id })

        val partly = message(anna, MessageContent.Moment(MomentDescriptor.retracting(bensMark.id, listOf("chat_web0"))))
        assertTrue(rows(listOf(photo, bensMark, partly)).any { it is MessageListContentModel.Moment })
        val notTheOwner = message(ben, MessageContent.Moment(MomentDescriptor.retracting(bensMark.id, null)))
        assertTrue(rows(listOf(photo, bensMark, notTheOwner)).any { it is MessageListContentModel.Moment })
        assertEquals(setOf(retraction.id), momentsInWindow(listOf(retraction), me).leftOut)
    }
}
