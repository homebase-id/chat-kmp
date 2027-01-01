package id.homebase.chat.data

import id.homebase.api.common.OdinId
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ConversationPeerTest {
    private val self = OdinId("frodo.test")
    private val sam = OdinId("sam.test")

    private fun conversation(vararg participants: OdinId, id: Uuid = Uuid.random()) = ConversationUiModel(
        id = id,
        name = "",
        latestMessageTimestamp = Instant.fromEpochMilliseconds(0),
        avatarInitials = "",
        avatarTiny = null,
        lastRead = Instant.fromEpochMilliseconds(0),
        dirty = false,
        avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
        admins = emptySet(),
        participants = participants.toList(),
    )

    @Test
    fun thePeerIsNeverUsWhoeverStartedTheChat() {
        assertEquals(sam, conversation(self, sam).peerOf(self))
        assertEquals(sam, conversation(sam, self).peerOf(self))
    }

    @Test
    fun withoutASignedInIdentityThereIsNoPeer() = assertNull(conversation(self, sam).peerOf(null))

    @Test
    fun aGroupAndTheChatWithYourselfHaveNoPeer() {
        assertNull(conversation(self, sam).copy(isGroup = true).peerOf(self))
        assertNull(conversation(self, id = ChatProtocol.ConversationWithYourselfId).peerOf(self))
    }
}
