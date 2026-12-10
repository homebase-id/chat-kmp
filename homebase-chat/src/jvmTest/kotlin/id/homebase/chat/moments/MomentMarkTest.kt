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

    private fun entry(message: MessageUiModel, mine: List<Uuid>? = null, flag: Boolean = true, busy: Boolean = false) =
        momentMenuEntry(message, flag, mine, busy)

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
        assertNull(entry(target, mine = listOf(Uuid.random()), flag = false))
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
        assertNull(entry(photos(), mine = listOf(Uuid.random()), busy = true))
    }

    @Test
    fun markedByMe_offersRemoveOfMyMarks() {
        val marks = listOf(Uuid.random(), Uuid.random())
        assertEquals(MomentMenuEntry.Remove(marks), entry(photos(), mine = marks))
        assertEquals(MomentMenuEntry.Mark, entry(photos(), mine = emptyList()))
    }

    @Test
    fun someoneElsesMomentMessage_offersNothing_myOwnOffersRemove() {
        val theirs = shared(anna)
        assertNull(entry(theirs))
        val mine = shared(me)
        assertEquals(MomentMenuEntry.Remove(listOf(mine.id)), entry(mine, mine = listOf(mine.id)))
    }

    @Test
    fun myMoments_areMyUndeletedMarksByTarget_andMyOwnSharedMoments() {
        val target = photos()
        val myMark = mark(me, target, listOf("chat_web0"))
        val myOtherMark = mark(null, target, listOf("chat_web1"))
        val theirMark = mark(anna, target)
        val myDeletedMark = mark(me, target).copy(isDeleted = true)
        val myShare = shared(me)
        val theirShare = shared(anna)

        val moments = conversationMoments(
            listOf(myMark, myOtherMark, theirMark, myDeletedMark, myShare, theirShare), emptyList(), me,
        )

        assertEquals(
            mapOf(target.id to listOf(myMark.id, myOtherMark.id), myShare.id to listOf(myShare.id)),
            moments.mine,
        )
    }

    @Test
    fun mediaKeys_areTheStreamsItems_byHashElseByMessageAndKey() {
        val target = message(anna, listOf(photo("chat_web0"), photo("chat_web1")), mapOf("chat_web0" to hashA))
        val theirMark = mark(anna, target)
        val resolved = resolveMoments(listOf(theirMark), mapOf(target.id to target))

        val keys = conversationMoments(listOf(theirMark), resolved, me).mediaKeys

        assertEquals(setOf<Any>(hashA, target.id to "chat_web1"), keys)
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
        val keys = conversationMoments(listOf(first), resolveMoments(listOf(first), mapOf(target.id to target)), me).mediaKeys
        assertEquals(MomentMarkPlan.AlreadyMoment, planMomentMark(target, null, keys))
    }
}
