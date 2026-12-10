package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.toImmutableList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentMarkTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val hashA = Uuid.random()
    private val hashB = Uuid.random()
    private val noon = Instant.parse("2026-11-14T12:00:00Z")

    private fun photo(key: String) = PayloadDescriptor(key = key, contentType = "image/jpeg")

    private fun message(
        author: OdinId?,
        payloads: List<PayloadDescriptor>? = null,
        hashes: Map<String, Uuid> = emptyMap(),
        content: MessageContent? = null,
    ) = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = Uuid.NIL,
        content = "",
        userDate = noon,
        modified = null,
        created = noon,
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

    private fun photos(author: OdinId? = anna) = message(
        author, listOf(photo("chat_web0"), photo("chat_web1")), mapOf("chat_web0" to hashA, "chat_web1" to hashB),
    )

    private fun mark(author: OdinId?, target: MessageUiModel, keys: List<String>? = null) =
        message(author, content = MessageContent.Moment(MomentDescriptor.marking(target, keys)))

    private fun shared(author: OdinId?) = message(
        author, listOf(photo("chat_web0")),
        content = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hashA))),
    )

    private val all = MyMark(Uuid.random(), null, setOf("chat_web0", "chat_web1"))
    private fun only(key: String) = MyMark(Uuid.random(), listOf(key), setOf(key))
    private val conversation = Uuid.NIL

    private fun moments(moments: List<MessageUiModel>, targets: Map<Uuid, MessageUiModel>) =
        conversationMoments(conversation, moments, targets, me)

    private fun entry(
        message: MessageUiModel,
        myMarks: List<MyMark>? = emptyList(),
        flag: Boolean = true,
        busy: Boolean = false,
        pressed: String? = null,
    ) = momentMenuEntry(message, flag, myMarks, busy, pressed)

    @Test
    fun mySharedMomentStillSending_isHeldAsMine_andWithSharedAddsHashes() {
        val held = moments(listOf(shared(me).copy(isPendingSend = true)), emptyMap())
        assertEquals(setOf<Any>(hashA), held.mediaKeys)
        assertEquals(setOf<Any>(hashA), held.myMediaKeys)
        assertEquals(setOf<Any>(), moments(listOf(shared(anna).copy(isPendingSend = true)), emptyMap()).myMediaKeys)
        val after = ConversationMoments(conversation).withShared(listOf(hashB))
        assertEquals(setOf<Any>(hashB), after.mediaKeys)
        assertEquals(setOf<Any>(hashB), after.myMediaKeys)
    }

    @Test
    fun myMediaKeys_holdOnlyWhatMyMomentsShow() {
        val annasPhotos = photos(anna)
        val annasShare = shared(anna)
        val myMark = mark(me, annasPhotos, listOf("chat_web1"))
        val held = moments(listOf(annasShare, myMark), mapOf(annasPhotos.id to annasPhotos))
        assertEquals(setOf<Any>(hashA, hashB), held.mediaKeys)
        assertEquals(setOf<Any>(hashB), held.myMediaKeys)
        assertEquals(setOf(hashA), held.othersMedia.keys)
        assertEquals(setOf<Any>(hashA), moments(listOf(shared(null)), emptyMap()).myMediaKeys)
    }

    @Test
    fun ownAndReceivedPhotos_offerMark() {
        assertEquals(MomentMenuEntry.Mark, entry(photos(anna)))
        assertEquals(MomentMenuEntry.Mark, entry(photos(me)))
        assertEquals(MomentMenuEntry.Mark, entry(photos(null)))
    }

    @Test
    fun flagOff_offersNothing() {
        val target = photos()
        assertNull(entry(target, flag = false))
        assertNull(entry(target, listOf(all), flag = false))
    }

    @Test
    fun noMomentMedia_offersNothing() {
        val sticker = PayloadDescriptor(key = "chat_web0", contentType = "image/png", descriptorContent = """{"isSticker":true}""")
        assertNull(entry(message(anna)))
        assertNull(entry(message(anna, listOf(PayloadDescriptor(key = "chat_web0", contentType = "application/pdf")))))
        assertNull(entry(message(anna, listOf(sticker))))
    }

    @Test
    fun deletedUnsentOrBusy_offersNothing() {
        assertNull(entry(photos().copy(isDeleted = true)))
        assertNull(entry(photos(me).copy(isPendingSend = true)))
        assertNull(entry(photos(me).copy(isFailedSend = true)))
        assertNull(entry(photos(), busy = true))
        assertNull(entry(photos(), listOf(all), busy = true))
    }

    @Test
    fun aWholeSetMark_offersRemove_forTheSetAndEachItem() {
        assertEquals(MomentMenuEntry.Remove, entry(photos(), listOf(all)))
        assertEquals(MomentMenuEntry.Remove, entry(photos(), listOf(all), pressed = "chat_web1"))
    }

    @Test
    fun anItemMark_offersRemoveOnThatItem_andMarkOnTheRest() {
        val marks = listOf(only("chat_web0"))
        assertEquals(MomentMenuEntry.Remove, entry(photos(), marks, pressed = "chat_web0"))
        assertEquals(MomentMenuEntry.Mark, entry(photos(), marks, pressed = "chat_web1"))
        assertEquals(MomentMenuEntry.Mark, entry(photos(), marks), "the whole set still has an unmarked item")
        assertEquals(MomentMenuEntry.Remove, entry(photos(), marks + only("chat_web1")), "every item is covered")
    }

    @Test
    fun aSharedMomentMessage_isNeverMarked_mineIsRemoved_anothersHidden() {
        assertEquals(MomentMenuEntry.Hide, entry(shared(anna)))
        val mine = shared(me)
        assertEquals(MomentMenuEntry.Remove, momentMenuEntry(mine, true, emptyList(), false, null, mine = true))
    }

    @Test
    fun myMarks_areOnlyMySentUndeletedMarks_byTarget() {
        val target = photos()
        val myMark = mark(me, target, listOf("chat_web0"))
        val myOtherMark = mark(null, target, listOf("chat_web1"))
        val theirMark = mark(anna, target)
        val myDeletedMark = mark(me, target).copy(isDeleted = true)
        val mySendingMark = mark(me, target).copy(isPendingSend = true)
        val myFailedMark = mark(me, target).copy(isFailedSend = true)
        val myShare = shared(me)
        val theirShare = shared(anna)

        val moments = moments(
            listOf(myMark, myOtherMark, theirMark, myDeletedMark, mySendingMark, myFailedMark, myShare, theirShare),
            mapOf(target.id to target),
        )

        assertEquals(conversation, moments.conversationId)
        assertEquals(setOf(target.id), moments.mine.keys)
        assertEquals(
            setOf(
                MyMark(myMark.id, listOf("chat_web0"), setOf("chat_web0")),
                MyMark(myOtherMark.id, listOf("chat_web1"), setOf("chat_web1")),
            ),
            moments.mine.getValue(target.id).toSet(),
        )
    }

    @Test
    fun myMarkOfAPhotoSomeoneElsesMomentShows_isNotMine_soNoRemove() {
        val target = photos()
        val theirs = mark(anna, target, listOf("chat_web0"))
        val myLater = mark(me, target).copy(created = noon + 1.minutes)

        val mine = moments(listOf(theirs, myLater), mapOf(target.id to target)).mine[target.id].orEmpty()

        assertEquals(listOf(MyMark(myLater.id, null, setOf("chat_web1"))), mine)
        assertEquals(MomentMenuEntry.Mark, entry(target, mine, pressed = "chat_web0"))
        assertEquals(MomentMenuEntry.Remove, entry(target, mine, pressed = "chat_web1"))
    }

    @Test
    fun mediaKeys_areTheStreamsItems_byHashElseByMessageAndKey() {
        val target = message(anna, listOf(photo("chat_web0"), photo("chat_web1")), mapOf("chat_web0" to hashA))
        val theirMark = mark(anna, target)

        val keys = moments(listOf(theirMark), mapOf(target.id to target)).mediaKeys

        assertEquals(setOf<Any>(hashA, target.id to "chat_web1"), keys)
    }

    @Test
    fun unsentMarks_areNotInTheStream_butMyMarkStillSendingBlocksADuplicate() {
        val target = photos()
        val theirSending = mark(anna, target, listOf("chat_web0")).copy(isPendingSend = true)
        val myFailed = mark(me, target, listOf("chat_web0")).copy(isFailedSend = true)
        val mySending = mark(me, target, listOf("chat_web1")).copy(isPendingSend = true)

        val moments = moments(listOf(theirSending, myFailed, mySending), mapOf(target.id to target))

        assertEquals(setOf<Any>(hashB), moments.mediaKeys)
        assertEquals(emptyMap(), moments.mine)
    }

    @Test
    fun aMarkJustSent_joinsTheHeldState_soAQuickSecondTapFindsIt() {
        val target = photos()
        val moments = ConversationMoments(conversation).withMark(target, listOf("chat_web0"))

        assertEquals(emptyMap(), moments.mine, "a mark still sending isn't mine to remove")
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(target, listOf("chat_web0"), moments.mediaKeys))
        assertEquals(MomentMenuEntry.Mark, entry(target, moments.mine[target.id].orEmpty(), pressed = "chat_web0"))
        assertEquals(setOf<Any>(hashA, hashB), ConversationMoments(conversation).withMark(target, null).mediaKeys)
    }

    @Test
    fun aMarkWhoseEditIsPendingOrFailed_isStillSent_aCreateStillSendingIsNot() {
        val target = photos()
        val editing = mark(me, target, listOf("chat_web0")).copy(isPendingSend = true, versionTag = Uuid.random())
        val editFailed = mark(me, target, listOf("chat_web1")).copy(isFailedSend = true, versionTag = Uuid.random())
        val creating = mark(me, target).copy(isPendingSend = true)

        val moments = moments(listOf(editing, editFailed, creating), mapOf(target.id to target))

        assertEquals(setOf(editing.id, editFailed.id), moments.mine.getValue(target.id).map { it.id }.toSet())
        assertEquals(MomentMenuEntry.Remove, entry(target, moments.mine.getValue(target.id)))
    }

    @Test
    fun aMessageWhoseEditIsPending_canBeMarked() {
        assertEquals(MomentMenuEntry.Mark, entry(photos(me).copy(isPendingSend = true, versionTag = Uuid.random())))
    }

    @Test
    fun locationMapsAndTypedKindsArt_areNeverMomentMedia() {
        val map = PayloadDescriptor(key = ChatProtocol.PAYLOAD_KEY_LOCATION, contentType = "image/png")
        assertEquals(listOf("chat_web0"), message(anna, listOf(photo("chat_web0"), map)).momentMedia().map { it.key })
        val event = MessageContent.Event(null)
        assertEquals(emptyList(), message(anna, listOf(photo("chat_web0")), content = event).momentMedia())
        assertNull(entry(message(anna, listOf(photo("chat_web0")), content = event)))
    }

    @Test
    fun unmarkingTheWholeSet_deletesAllMyMarks() {
        val first = only("chat_web0")
        assertEquals(
            listOf(MarkChange.Delete(first.id), MarkChange.Delete(all.id)),
            planMomentUnmark(photos(), listOf(first, all), null),
        )
    }

    @Test
    fun unmarkingOneItem_ofABroaderMark_editsItToNameTheRest() {
        val target = message(anna, listOf(photo("chat_web0"), photo("chat_web1"), photo("chat_web2")))
        assertEquals(
            listOf(MarkChange.Edit(all.id, listOf("chat_web0", "chat_web2"))),
            planMomentUnmark(target, listOf(all), listOf("chat_web1")),
        )
        val pair = MyMark(Uuid.random(), listOf("chat_web0", "chat_web1"), setOf("chat_web0", "chat_web1"))
        assertEquals(listOf(MarkChange.Edit(pair.id, listOf("chat_web0"))), planMomentUnmark(target, listOf(pair), listOf("chat_web1")))
    }

    @Test
    fun unmarkingOneItem_deletesAMarkOfOnlyThatItem_andLeavesMarksNotNamingIt() {
        val first = only("chat_web0")
        val second = only("chat_web1")
        assertEquals(
            listOf(MarkChange.Delete(first.id), MarkChange.Edit(all.id, listOf("chat_web1"))),
            planMomentUnmark(photos(), listOf(first, all, second), listOf("chat_web0")),
        )
    }

    @Test
    fun unmarking_changesMyMarksThatShowNothing_too() {
        val target = photos()
        val theirs = mark(anna, target)
        val mine = mark(me, target, listOf("chat_web0")).copy(created = noon + 1.minutes)

        val myMarks = moments(listOf(theirs, mine), mapOf(target.id to target)).mine.getValue(target.id)

        assertEquals(listOf(MyMark(mine.id, listOf("chat_web0"), emptySet())), myMarks)
        assertEquals(MomentMenuEntry.Mark, entry(target, myMarks, pressed = "chat_web0"))
        assertEquals(listOf(MarkChange.Delete(mine.id)), planMomentUnmark(target, myMarks, listOf("chat_web0")))
    }

    @Test
    fun aNarrowedMark_keepsOnlyItsKeysHashes() {
        val descriptor = MomentDescriptor.marking(photos(), null).narrowedTo(listOf("chat_web1"))
        assertEquals(listOf("chat_web1"), descriptor.keys)
        assertEquals(mapOf("chat_web1" to hashB), descriptor.sourceHashes)
    }

    @Test
    fun beforeTheFirstRead_noEntry_andMarkingIsRefused() {
        assertNull(entry(photos(), myMarks = null))
        assertEquals(MomentMarkPlan.NotLoaded, planMomentMark(photos(), null, null))
    }

    @Test
    fun pressedItem_ofAMultiItemMessage_isMarkedAlone() {
        val target = photos()
        assertEquals(listOf("chat_web1"), target.momentKeysFor("chat_web1"))
        assertNull(target.momentKeysFor(null))
        assertNull(target.momentKeysFor("not_media"))
        assertNull(message(anna, listOf(photo("chat_web0"))).momentKeysFor("chat_web0"), "a single item is the whole set")
    }

    @Test
    fun markingTheWholeSet_withNothingInTheStream_sendsAll() {
        assertEquals(MomentMarkPlan.Send(null), planMomentMark(photos(), null, emptySet()))
        assertEquals(MomentMarkPlan.Send(listOf("chat_web1")), planMomentMark(photos(), listOf("chat_web1"), emptySet()))
    }

    @Test
    fun aPhotoAlreadyAMoment_bySourceHash_isLeftOut() {
        val target = photos()
        assertEquals(MomentMarkPlan.Send(listOf("chat_web1")), planMomentMark(target, null, setOf(hashA)))
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(target, listOf("chat_web0"), setOf(hashA)))
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(target, null, setOf(hashA, hashB)))
    }

    @Test
    fun anUnhashedPhotoAlreadyAMoment_byMessageAndKey_isLeftOut() {
        val target = message(anna, listOf(photo("chat_web0"), photo("chat_web1")))
        val inStream = setOf<Any>(target.id to "chat_web0")
        assertEquals(MomentMarkPlan.Send(listOf("chat_web1")), planMomentMark(target, null, inStream))
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(target, listOf("chat_web0"), inStream))
        val elsewhere = setOf<Any>(Uuid.random() to "chat_web0")
        assertEquals(MomentMarkPlan.Send(null), planMomentMark(target, null, elsewhere))
    }

    @Test
    fun theSameMarkTwice_findsTheFirst() {
        val target = photos()
        val first = mark(anna, target)
        val keys = moments(listOf(first), mapOf(target.id to target)).mediaKeys
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(target, null, keys))
    }
}
