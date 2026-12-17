package id.homebase.core.moments

import id.homebase.api.common.OdinId
import id.homebase.core.avatars.ConversationAvatarModel
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.moments.carriedCommentId
import id.homebase.chat.moments.carriedMomentId
import id.homebase.chat.services.XorIdUtil
import id.homebase.core.moments.services.MomentChats
import id.homebase.core.moments.services.chatsOfOthersMoment
import id.homebase.core.moments.services.momentChats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentsMigrationTest {
    private val anna = OdinId("anna.demo.rocks")
    private val ben = OdinId("ben.demo.rocks")
    private val cat = OdinId("cat.demo.rocks")

    private fun chat(vararg others: OdinId, me: OdinId = anna, group: Boolean = others.size > 1, createdMs: Long = 0, id: Uuid = Uuid.random()) =
        ConversationUiModel(
            id = id,
            name = "",
            lastMessage = "",
            latestMessageTimestamp = Instant.fromEpochMilliseconds(0),
            avatarInitials = "",
            avatarTiny = null,
            lastRead = Instant.fromEpochMilliseconds(0),
            avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
            admins = emptySet(),
            participants = listOf(me) + others,
            isGroup = group,
            fileCreated = Instant.fromEpochMilliseconds(createdMs),
        )

    @Test
    fun aMomentToNobodyGoesToMyNotes() {
        assertEquals(MomentChats.NoteToSelf, momentChats(emptySet(), null, emptyList(), anna))
    }

    @Test
    fun aMomentToOnePersonGoesToOurOneToOne() {
        assertEquals(MomentChats.OneOnOnes(listOf(ben)), momentChats(setOf(ben), null, listOf(chat(ben, cat)), anna))
    }

    @Test
    fun aMomentToExactlyAGroupsMembersGoesToTheEarliestSuchGroup() {
        val later = chat(ben, cat, createdMs = 20)
        val earlier = chat(ben, cat, createdMs = 10)
        val bigger = chat(ben, cat, OdinId("dan.demo.rocks"), createdMs = 1)
        assertEquals(MomentChats.In(earlier.id), momentChats(setOf(ben, cat), null, listOf(later, bigger, earlier), anna))
    }

    @Test
    fun aMomentToSeveralWithoutTheirGroupGoesToEachOneToOne() {
        assertEquals(MomentChats.OneOnOnes(listOf(ben, cat)), momentChats(setOf(cat, ben), null, listOf(chat(ben)), anna))
    }

    @Test
    fun theChatAMomentWasSharedFromWinsWhileIHaveIt() {
        val from = chat(ben)
        assertEquals(MomentChats.In(from.id), momentChats(setOf(ben, cat), from.id, listOf(from, chat(ben, cat)), anna))
        assertEquals(MomentChats.OneOnOnes(listOf(ben)), momentChats(setOf(ben), Uuid.random(), listOf(from), anna))
    }

    @Test
    fun aMomentWhoseChatILeftOrDeletedIsNotCarriedAndNeverReopensIt() {
        val left = chat(ben, cat).copy(conversationState = ConversationState.Left)
        assertEquals(MomentChats.Gone, momentChats(setOf(ben, cat), left.id, listOf(left), anna))
        assertEquals(MomentChats.Gone, momentChats(setOf(ben, cat), null, listOf(left), anna))
        val live = chat(ben, cat)
        assertEquals(MomentChats.In(live.id), momentChats(setOf(ben, cat), null, listOf(left, live), anna))
    }

    @Test
    fun aRecipientLooksInEveryChatTheAuthorCanHavePicked() {
        val group = chat(anna, cat, me = ben)
        val from = Uuid.random()
        val chats = chatsOfOthersMoment(anna, setOf(anna, cat), from, listOf(group, chat(anna, me = ben)), ben)
        assertEquals(listOf(from, group.id, XorIdUtil.getNewXorId(ben.domainName, anna.domainName)), chats)
    }

    @Test
    fun carriedIdsAreTheSameEverywhereAndDifferPerChat() {
        val moment = Uuid.random()
        val one = Uuid.random()
        val two = Uuid.random()
        assertEquals(carriedMomentId(moment, one), carriedMomentId(moment, one))
        assertNotEquals(carriedMomentId(moment, one), carriedMomentId(moment, two))
        assertNotEquals(carriedMomentId(moment, one), carriedCommentId(moment, one))
    }
}
