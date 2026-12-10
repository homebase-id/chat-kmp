package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentsStripTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val carl = OdinId("carl.test")
    private val dora = OdinId("dora.test")
    private val noon = Instant.parse("2026-11-14T12:00:00Z")

    private fun at(minute: Int) = noon + minute.minutes

    private fun moment(by: OdinId, minute: Int, name: String = ""): ChatMoment {
        val message = MessageUiModel(
            id = Uuid.random(),
            globalTransitId = null,
            fileId = Uuid.random(),
            conversationId = Uuid.NIL,
            content = "",
            // The sender's clock; seen state goes by the server's.
            userDate = noon,
            modified = null,
            created = at(minute),
            originalAuthor = by,
            sender = by,
            displayName = name,
            isPendingSend = false,
            versionTag = Uuid.NIL,
            messageAppData = MessageAppData(),
            reactionPreview = null,
            previewThumbnail = null,
            payloads = null,
            keyHeader = KeyHeader.empty(),
            hasMore = false,
            dataType = ChatProtocol.ChatMomentMessageDataType,
        )
        return ChatMoment(message, null, message, emptyList(), emptyMap())
    }

    @Test
    fun noMomentsNoStrip() {
        assertNull(momentsStrip(emptyList(), seenUpTo = null, self = me))
    }

    @Test
    fun countsOthersMomentsAfterTheWatermark() {
        val seen = moment(anna, 1)
        val mine = moment(me, 5)
        val unseen = listOf(moment(anna, 3), moment(ben, 4))
        val strip = momentsStrip(listOf(seen, mine) + unseen, seenUpTo = at(2), self = me)!!
        assertEquals(2, strip.unseenCount)
        assertEquals(listOf(ben, anna), strip.people.map { it.odinId })
    }

    @Test
    fun aMomentAtTheWatermarkIsSeen() {
        val strip = momentsStrip(listOf(moment(anna, 2)), seenUpTo = at(2), self = me)!!
        assertEquals(0, strip.unseenCount)
        assertTrue(strip.people.isEmpty())
    }

    @Test
    fun nothingSeenYetMakesEveryReceivedMomentUnseen() {
        val strip = momentsStrip(listOf(moment(anna, 1), moment(me, 2), moment(anna, 3)), seenUpTo = null, self = me)!!
        assertEquals(2, strip.unseenCount)
        assertEquals(listOf(anna), strip.people.map { it.odinId })
    }

    @Test
    fun opensAtTheOldestUnseen() {
        val oldestUnseen = moment(ben, 3)
        val moments = listOf(moment(anna, 5), moment(anna, 1), oldestUnseen, moment(carl, 4))
        assertEquals(oldestUnseen.momentMessageId, momentsStrip(moments, seenUpTo = at(2), self = me)!!.openAt)
    }

    @Test
    fun opensAtTheNewestWhenAllAreSeen() {
        val newest = moment(me, 9)
        val moments = listOf(moment(anna, 1), newest, moment(ben, 4))
        val strip = momentsStrip(moments, seenUpTo = at(8), self = me)!!
        assertEquals(0, strip.unseenCount)
        assertEquals(newest.momentMessageId, strip.openAt)
    }

    @Test
    fun aGroupShowsAtMostThreePeopleNewestFirst() {
        val moments = listOf(moment(anna, 1), moment(ben, 2), moment(carl, 3), moment(dora, 4), moment(anna, 5))
        val strip = momentsStrip(moments, seenUpTo = null, self = me)!!
        assertEquals(5, strip.unseenCount)
        assertEquals(MaxMomentsStripPeople, strip.people.size)
        assertEquals(listOf(anna, dora, carl), strip.people.map { it.odinId })
    }

    @Test
    fun aPersonIsNamedAsTheChatNamesThem() {
        val strip = momentsStrip(listOf(moment(anna, 1, name = "Anna"), moment(ben, 2)), seenUpTo = null, self = me)!!
        assertEquals(listOf(ben.domainName, "Anna"), strip.people.map { it.name })
    }

    @Test
    fun seenUpToOnlyMovesForward() {
        assertEquals(at(3), advancedMomentsSeenUpTo(null, at(3)))
        assertEquals(at(4), advancedMomentsSeenUpTo(at(3), at(4)))
        assertNull(advancedMomentsSeenUpTo(at(3), at(3)))
        assertNull(advancedMomentsSeenUpTo(at(3), at(2)))
    }

    @Test
    fun theStripShowsOnlyAtTheEndWithMomentsAndTheFlag() {
        val strip = momentsStrip(listOf(moment(anna, 1)), seenUpTo = null, self = me)
        assertTrue(showsMomentsStrip(momentsInChat = true, strip = strip, atEnd = true, searching = false))
        assertFalse(showsMomentsStrip(momentsInChat = true, strip = strip, atEnd = false, searching = false))
        assertFalse(showsMomentsStrip(momentsInChat = true, strip = null, atEnd = true, searching = false))
        assertFalse(showsMomentsStrip(momentsInChat = false, strip = strip, atEnd = true, searching = false))
        assertFalse(showsMomentsStrip(momentsInChat = true, strip = strip, atEnd = true, searching = true))
    }
}
