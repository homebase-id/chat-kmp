package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageSenderServiceTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.ActionPolicy
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentRemoveTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val carol = OdinId("carol.test")
    private val hashA = Uuid.random()
    private val hashB = Uuid.random()
    private val noon = Instant.parse("2026-11-14T12:00:00Z")
    private var minute = 0

    private fun photo(key: String) = PayloadDescriptor(key = key, contentType = "image/jpeg")

    private fun message(
        author: OdinId?,
        payloads: List<PayloadDescriptor>? = null,
        hashes: Map<String, Uuid> = emptyMap(),
        content: MessageContent? = null,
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
            localReadTimestamp = null,
            isPendingSend = false,
            versionTag = Uuid.NIL,
            messageAppData = MessageAppData(sourceHashesJson = MessageAppData.sourceHashesJson(hashes)),
            reactionPreview = null,
            previewThumbnail = null,
            payloads = payloads?.toImmutableList(),
            keyHeader = KeyHeader.empty(),
            hasMore = false,
            messageContent = content,
            dataType = if (content is MessageContent.Moment) ChatProtocol.ChatMomentMessageDataType else 0,
        )
    }

    private fun photos(author: OdinId?) = message(
        author, listOf(photo("chat_web0"), photo("chat_web1")), mapOf("chat_web0" to hashA, "chat_web1" to hashB),
    )

    private fun mark(author: OdinId?, target: MessageUiModel, keys: List<String>? = null) =
        message(author, content = MessageContent.Moment(MomentDescriptor.marking(target, keys)))

    private fun shared(author: OdinId?, retracted: Boolean? = null) = message(
        author, listOf(photo("chat_web0")),
        content = MessageContent.Moment(MomentDescriptor.shared("Temple", mapOf("chat_web0" to hashA)).copy(retracted = retracted)),
    )

    private fun retraction(author: OdinId?, moment: MessageUiModel, keys: List<String>? = null) =
        message(author, content = MessageContent.Moment(MomentDescriptor.retracting(moment.id, keys)))

    private fun stream(vararg moments: MessageUiModel, targets: List<MessageUiModel> = emptyList(), hidden: Boolean = false) =
        targets.associateBy { it.id }.let { byId -> resolveMoments(moments.toList(), byId, retractionsIn(moments.toList(), byId, me), leaveOutHidden = hidden) }

    // --- resolveMoments ---

    @Test
    fun theOwnersRetraction_takesTheMomentOut() {
        val annas = photos(anna)
        val bensMark = mark(ben, annas)
        assertEquals(emptyList(), stream(bensMark, retraction(anna, bensMark), targets = listOf(annas)))
    }

    @Test
    fun aRetractionFromAnyoneButTheOwner_isIgnored() {
        val annas = photos(anna)
        val bensMark = mark(ben, annas)
        val byMarker = retraction(ben, bensMark)
        val byCarol = retraction(carol, bensMark)
        assertEquals(listOf(bensMark.id), stream(bensMark, byMarker, byCarol, targets = listOf(annas)).map { it.momentMessageId })
    }

    @Test
    fun myOwnRetraction_ofAMarkOfMyPhoto_countsWithMyAuthorLeftOff() {
        val mine = photos(null)
        val bensMark = mark(ben, mine)
        assertEquals(emptyList(), stream(bensMark, retraction(null, bensMark), targets = listOf(mine)))
        assertEquals(emptyList(), stream(bensMark, retraction(me, bensMark), targets = listOf(mine)))
    }

    @Test
    fun aRetractionWithKeys_takesOnlyThose_andRetractionsAddUp() {
        val annas = photos(anna)
        val bensMark = mark(ben, annas)
        val one = retraction(anna, bensMark, listOf("chat_web1"))
        assertEquals(listOf("chat_web0"), stream(bensMark, one, targets = listOf(annas)).single().payloads.map { it.key })
        val other = retraction(anna, bensMark, listOf("chat_web0"))
        assertEquals(emptyList(), stream(bensMark, one, other, targets = listOf(annas)))
    }

    @Test
    fun aSharedMoment_isRetractedByItsFlag_orByItsSendersRetraction_notByAnotherMembers() {
        assertEquals(emptyList(), stream(shared(anna, retracted = true)))
        val annas = shared(anna)
        assertEquals(emptyList(), stream(annas, retraction(anna, annas)))
        assertEquals(listOf(annas.id), stream(annas, retraction(ben, annas)).map { it.momentMessageId })
    }

    @Test
    fun aRetractedMoment_letsALaterMomentOfTheSamePhotoShowIt() {
        val annas = photos(anna)
        val bensMark = mark(ben, annas)
        val carolsMark = mark(carol, annas)
        assertEquals(listOf(bensMark.id), stream(bensMark, carolsMark, targets = listOf(annas)).map { it.momentMessageId })
        assertEquals(
            listOf(carolsMark.id),
            stream(bensMark, carolsMark, retraction(anna, bensMark), targets = listOf(annas)).map { it.momentMessageId },
        )
    }

    @Test
    fun aRetractionOfARetraction_orOfAMissingMoment_changesNothing() {
        val annas = shared(anna)
        val first = retraction(anna, annas)
        val byId = listOf(annas, first).associateBy { it.id }
        assertEquals(mapOf<Uuid, Set<String>?>(annas.id to null), honouredRetractions(listOf(annas, first, retraction(anna, first)), byId::get, me))
        assertEquals(emptyMap(), honouredRetractions(listOf(retraction(anna, photos(anna))), { null }, me))
    }

    @Test
    fun hiddenMoments_leaveOnlyMyStream() {
        val annas = photos(anna)
        val hidden = mark(ben, annas).copy(isMomentHidden = true)
        assertEquals(emptyList(), stream(hidden, targets = listOf(annas), hidden = true))
        assertEquals(listOf(hidden.id), stream(hidden, targets = listOf(annas)).map { it.momentMessageId })
    }

    // --- ConversationMoments.others ---

    @Test
    fun others_areEveryoneElsesSentMarks_lessWhatTheOwnerRetracted() {
        val mine = photos(me)
        val bensMark = mark(ben, mine)
        val carolsMark = mark(carol, mine).copy(isMomentHidden = true)
        val myMark = mark(me, mine, listOf("chat_web0"))
        val held = conversationMoments(Uuid.NIL, listOf(bensMark, carolsMark, myMark, retraction(me, bensMark, listOf("chat_web0"))), mapOf(mine.id to mine), me)
        assertEquals(
            listOf(OtherMark(bensMark.id, listOf("chat_web1"), false), OtherMark(carolsMark.id, null, true)),
            held.others[mine.id],
        )
        val gone = conversationMoments(Uuid.NIL, listOf(bensMark, retraction(me, bensMark)), mapOf(mine.id to mine), me)
        assertNull(gone.others[mine.id])
    }

    // --- the menu ---

    private fun entry(message: MessageUiModel, others: List<OtherMark>, myMarks: List<MyMark> = emptyList(), pressed: String? = null) =
        momentMenuEntry(message, true, myMarks, false, pressed, others, me)

    @Test
    fun onMyPhotoOthersMarked_theOwnerGetsRemove() {
        val mine = photos(me)
        assertEquals(MomentMenuEntry.Remove, entry(mine, others = listOf(OtherMark(Uuid.random(), null, false))))
        assertEquals(
            MomentMenuEntry.Remove,
            entry(mine, others = listOf(OtherMark(Uuid.random(), listOf("chat_web1"), false)), pressed = "chat_web1"),
        )
        assertEquals(
            MomentMenuEntry.Mark,
            entry(mine, others = listOf(OtherMark(Uuid.random(), listOf("chat_web1"), false)), pressed = "chat_web0"),
        )
    }

    @Test
    fun myPhotoWithMyAuthorLeftOff_isStillMine_forTheOwnersRemove() {
        assertEquals(MomentMenuEntry.Remove, entry(photos(null), others = listOf(OtherMark(Uuid.random(), null, false))))
    }

    @Test
    fun anUnsentRetraction_countsForNothing() {
        val annas = photos(anna)
        val bensMark = mark(ben, annas)
        val pending = retraction(anna, bensMark).copy(isPendingSend = true)
        assertEquals(listOf(bensMark.id), stream(bensMark, pending, targets = listOf(annas)).map { it.momentMessageId })
        val window = momentsInWindow(listOf(annas, bensMark, pending), me)
        assertFalse(pending.id in window.leftOut)
        assertFalse(bensMark.id in window.leftOut)
        val sent = retraction(anna, bensMark)
        assertEquals(setOf(sent.id, bensMark.id), momentsInWindow(listOf(annas, bensMark, sent), me).leftOut)
    }

    @Test
    fun aTakenBackShare_actsLikeAPlainPhotoMessage_exceptEdit() {
        assertEquals(ActionPolicy.Standard.copy(allowEdit = false), shared(anna, retracted = true).actionPolicy)
    }

    @Test
    fun aMomentStillSendingOrFailed_offersNoCopyOrPin() {
        val policy = shared(anna).actionPolicy
        assertFalse(policy.allowCopy)
        assertFalse(policy.allowPin)
        assertFalse(policy.allowEdit)
    }

    @Test
    fun onSomeoneElsesPhotoOthersMarked_iGetHideForMe_untilHidden() {
        val annas = photos(anna)
        val bens = OtherMark(Uuid.random(), null, false)
        assertEquals(MomentMenuEntry.Hide, entry(annas, others = listOf(bens)))
        assertNull(entry(annas, others = listOf(bens.copy(hidden = true))), "already a moment, only in marks I hid")
        val hiddenOnly = conversationMoments(Uuid.NIL, listOf(mark(ben, annas).copy(isMomentHidden = true)), mapOf(annas.id to annas), me)
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(annas, null, hiddenOnly.mediaKeys))
        assertEquals(MomentMenuEntry.Mark, entry(annas, others = emptyList()))
    }

    @Test
    fun aWholeSet_isRemoveWhenAnyItemIsMine_andHideOnlyWhenNoneIs() {
        val annas = photos(anna)
        val myOne = MyMark(Uuid.random(), listOf("chat_web0"), setOf("chat_web0"))
        val bens = OtherMark(Uuid.random(), listOf("chat_web1"), false)
        assertEquals(MomentMenuEntry.Remove, entry(annas, others = listOf(bens), myMarks = listOf(myOne)))
        assertEquals(MomentMenuEntry.Mark, entry(annas, others = listOf(bens)))
        assertEquals(MomentMenuEntry.Hide, entry(annas, others = listOf(bens, OtherMark(Uuid.random(), listOf("chat_web0"), true))))
    }

    @Test
    fun theOwner_isWhoeverPostedTheMessageHere_soAForwarderOwnsTheirForward() {
        val forwardedByMe = photos(anna).copy(sender = me)
        val bensMark = mark(ben, forwardedByMe)
        assertEquals(emptyList(), stream(bensMark, retraction(me, bensMark), targets = listOf(forwardedByMe)))
        assertEquals(listOf(bensMark.id), stream(bensMark, retraction(anna, bensMark), targets = listOf(forwardedByMe)).map { it.momentMessageId })
        assertEquals(MomentMenuEntry.Remove, entry(forwardedByMe, others = listOf(OtherMark(bensMark.id, null, false))))
        assertEquals(MomentMenuEntry.Hide, entry(photos(me).copy(sender = anna), others = listOf(OtherMark(bensMark.id, null, false))))
    }

    @Test
    fun aMessageWithNoKnownPoster_isNobodys() {
        val unknown = photos(null)
        val bensMark = mark(ben, unknown)
        val other = OtherMark(bensMark.id, null, false)
        assertNull(unknown.postedBy(null))
        assertEquals(MomentMenuEntry.Hide, momentMenuEntry(unknown, true, emptyList(), false, null, listOf(other), self = null))
        val byId = listOf(unknown, bensMark).associateBy { it.id }
        assertEquals(emptyMap(), honouredRetractions(listOf(bensMark, retraction(null, bensMark)), byId::get, null))
    }

    @Test
    fun myRetractionStillSending_alreadyTakesTheMarkOutOfOthers() {
        val mine = photos(me)
        val bensMark = mark(ben, mine)
        val sending = retraction(me, bensMark).copy(isPendingSend = true)
        assertNull(conversationMoments(Uuid.NIL, listOf(bensMark, sending), mapOf(mine.id to mine), me).others[mine.id])
        assertEquals(1, conversationMoments(Uuid.NIL, listOf(bensMark, sending.copy(isFailedSend = true, isPendingSend = false)), mapOf(mine.id to mine), me).others[mine.id]?.size)
    }

    @Test
    fun myOwnMarks_stillGetRemove_onSomeoneElsesPhoto() {
        val annas = photos(anna)
        val myMark = MyMark(Uuid.random(), null, setOf("chat_web0", "chat_web1"))
        assertEquals(MomentMenuEntry.Remove, entry(annas, others = listOf(OtherMark(Uuid.random(), null, false)), myMarks = listOf(myMark)))
    }

    @Test
    fun aRetractedShare_isShownAsAPlainPhotoMessage_withItsDescription() {
        val shown = shared(anna, retracted = true).asShownMessage()
        assertNull(shown.messageContent)
        assertEquals("Temple", shown.content)
        val live = shared(anna)
        assertEquals(live, live.asShownMessage())
    }

    @Test
    fun retractions_takeTheWholeMarkForTheSet_orTheItem() {
        val whole = OtherMark(Uuid.random(), null, false)
        val two = OtherMark(Uuid.random(), listOf("chat_web0", "chat_web1"), false)
        val onlyOne = OtherMark(Uuid.random(), listOf("chat_web1"), false)
        val elsewhere = OtherMark(Uuid.random(), listOf("chat_web0"), false)
        assertEquals(
            listOf(MomentRetraction(whole.id, null), MomentRetraction(two.id, null)),
            planMomentRetractions(listOf(whole, two), null),
        )
        assertEquals(
            listOf(MomentRetraction(whole.id, listOf("chat_web1")), MomentRetraction(two.id, listOf("chat_web1")), MomentRetraction(onlyOne.id, null)),
            planMomentRetractions(listOf(whole, two, onlyOne, elsewhere), listOf("chat_web1")),
        )
    }

    @Test
    fun hiding_takesEachUnhiddenMarkNamingTheItem_whole() {
        val whole = OtherMark(Uuid.random(), null, false)
        val hidden = OtherMark(Uuid.random(), null, true)
        val elsewhere = OtherMark(Uuid.random(), listOf("chat_web0"), false)
        assertEquals(listOf(whole.id), planMomentHide(listOf(whole, hidden, elsewhere), listOf("chat_web1")))
        assertEquals(listOf(whole.id, elsewhere.id), planMomentHide(listOf(whole, hidden, elsewhere), null))
    }

    @Test
    fun aRetraction_isSentQuietly() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val conversationId = fixture.seedConversation(others = listOf("alice.test"))

            service.sendMomentRetraction(MomentRetraction(Uuid.random(), listOf("chat_web0")), conversationId)

            val row = fixture.drainOutboxInDependencyOrder().single { it.uploadType == DriveOutboxUploader.UploadNewFile }
            val request = OdinSystemSerializer.deserialize<UploadFileRequest>(row.json.decodeToString())
            assertEquals(false, request.transitOptions?.useAppNotification)
            assertEquals(ChatProtocol.ChatMomentMessageDataType, request.metadata.appData.dataType)
        }
    }
}
