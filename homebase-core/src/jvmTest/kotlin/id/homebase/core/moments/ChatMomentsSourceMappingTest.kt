package id.homebase.core.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.ChatMoment
import id.homebase.chat.services.MessageAppData
import id.homebase.core.moments.services.MomentSource
import id.homebase.core.moments.services.chatComment
import id.homebase.core.moments.services.chatMomentFeedItem
import id.homebase.core.moments.services.view
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ChatMomentsSourceMappingTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val chatDrive = Uuid.random()
    private val conversationId = Uuid.random()
    private val photo = PayloadDescriptor(key = "chat_web0", contentType = "image/jpeg")
    private val hearts = ReactionSummary(reactions = mapOf("h" to ReactionEntry("h", 2, """{"emoji":"❤️"}""")))

    private fun message(
        author: OdinId?,
        at: String,
        payloads: List<PayloadDescriptor>? = null,
        reactions: ReactionSummary? = null,
        own: List<String> = emptyList(),
    ) = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = conversationId,
        content = "nice",
        userDate = Instant.parse(at),
        modified = null,
        created = Instant.parse(at),
        originalAuthor = author,
        sender = author,
        displayName = author?.domainName.orEmpty(),
        isPendingSend = false,
        versionTag = Uuid.random(),
        messageAppData = MessageAppData(),
        reactionPreview = reactions,
        ownReactions = own.toImmutableList(),
        previewThumbnail = null,
        payloads = payloads?.toImmutableList() ?: persistentListOf(),
        keyHeader = KeyHeader.empty(),
        hasMore = false,
    )

    private fun moment(message: MessageUiModel, source: MessageUiModel = message) = ChatMoment(
        message = message,
        description = "Temple",
        source = source,
        payloads = listOf(photo),
        sourceHashes = emptyMap(),
    )

    @Test
    fun aSharedMoment_isItsOwnMessage_withItsReactions() {
        val annas = message(anna, "2026-11-14T12:00:00Z", listOf(photo), hearts, own = listOf("❤️"))
        val item = moment(annas).chatMomentFeedItem(me, chatDrive)

        assertEquals(annas.id, item.id)
        assertEquals(annas.fileId, item.fileId)
        assertEquals(chatDrive, item.driveId)
        assertEquals(listOf(photo), item.payloads)
        assertEquals("Temple", item.description)
        assertEquals(hearts, item.reactionPreview)
        assertEquals(listOf("❤️"), item.ownReactions)
        assertEquals(anna, item.senderOdinId)
        assertEquals(anna, item.originalAuthor)
        assertTrue(item.recipients.isEmpty())
        assertEquals(MomentSource.Conversation(conversationId), item.source)
        val chat = item.inChat!!
        assertNull(chat.sentBy)
        assertFalse(chat.isMarked)
        assertFalse(chat.removesForEveryone)
    }

    @Test
    fun aMark_showsTheMarkedMessage_itsReactions_andWhoSentAndWhoMarked() {
        val annas = message(anna, "2026-11-14T12:00:00Z", listOf(photo), hearts)
        val bens = message(ben, "2026-11-15T09:00:00Z")
        val item = moment(bens, source = annas).chatMomentFeedItem(me, chatDrive)

        assertEquals(bens.id, item.id)
        assertEquals(annas.fileId, item.fileId)
        assertEquals(annas.keyHeader, item.keyHeader)
        assertEquals(hearts, item.reactionPreview)
        assertEquals(annas.userDate.toEpochMilliseconds(), item.userDateMs)
        assertEquals(bens.userDate.toEpochMilliseconds(), item.createdMs)
        assertEquals(ben, item.senderOdinId)
        assertEquals(anna, item.originalAuthor)
        assertEquals(bens.versionTag, item.versionTag)
        val chat = item.inChat!!
        assertEquals(anna, chat.sentBy)
        assertTrue(chat.isMarked)
    }

    @Test
    fun myMarkOfMyPhoto_isMine_andRemovedForEveryone() {
        val mine = message(null, "2026-11-14T12:00:00Z", listOf(photo))
        val myMark = message(null, "2026-11-15T09:00:00Z")
        val item = moment(myMark, source = mine).chatMomentFeedItem(me, chatDrive)

        assertNull(item.senderOdinId)
        assertEquals(me, item.originalAuthor)
        val chat = item.inChat!!
        assertNull(chat.sentBy)
        assertTrue(chat.removesForEveryone)
    }

    @Test
    fun aReply_isAReadOnlyComment_withItsReactions() {
        val annas = message(anna, "2026-11-14T12:00:00Z", listOf(photo))
        val reply = message(ben, "2026-11-14T12:05:00Z", reactions = hearts)
        val comment = reply.chatComment(annas.id, chatDrive)

        assertEquals(reply.id, comment.id)
        assertEquals(annas.id, comment.momentId)
        assertEquals(ben, comment.senderOdinId)
        assertEquals("nice", comment.body)
        assertEquals(hearts, comment.reactionPreview)
        assertEquals(chatDrive, comment.driveId)
        assertNull(comment.versionTag)
    }

    @Test
    fun view_readsThroughAtEveryValue() = runTest {
        val loaded = MutableStateFlow<List<Int>?>(null)
        val isLoaded = loaded.view { it != null }
        val sizes = loaded.view { it.orEmpty().size }
        assertFalse(isLoaded.value)

        loaded.value = listOf(1, 2)

        assertTrue(isLoaded.value)
        assertEquals(2, sizes.value)
        assertEquals(listOf(true), isLoaded.take(1).toList())
    }
}
