package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.Outbox
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.testConversation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest

/** What a member change made offline leaves in the send queue, with the app's own message sender, emptied as once back online. */
class GroupChangeSendQueueTest {

    private val alice = "alice.test"
    private val bob = "bob.test"
    private val carol = "carol.test"

    private suspend fun ConversationServiceTestFixture.group(admins: List<String>, localTags: List<Uuid> = emptyList()): Uuid {
        val id = seedGroup(others = listOf(alice, bob, carol), adminDomains = admins, localTags = localTags)
        conversations.register(testConversation(id, testDomain, listOf(alice, bob, carol)))
        return id
    }

    private suspend fun ConversationServiceTestFixture.send(conversationId: Uuid, text: String): Uuid {
        val id = Uuid.random()
        messageSender.sendNewMessage(id, conversationId, text, previousMessageUniqueId = null, payloadBundle = null)
        return id
    }

    private suspend fun ConversationServiceTestFixture.emptied(): List<Uuid> {
        val sent = drainOutboxInDependencyOrder().map(Outbox::uniqueId)
        assertEquals(0, dbm.outbox.count(), "rows are left that never go out")
        return sent
    }

    private fun List<Uuid>.messagesBefore(conversationId: Uuid) = take(indexOf(conversationId).also { assertTrue(it >= 0) })

    @Test
    fun leaving_goesOut_theMessageBeforeTheFile() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this, realMessageSender = true)
            val group = fixture.group(admins = listOf(fixture.testDomain, alice))

            service.leaveGroup(group)

            assertEquals(1, fixture.emptied().messagesBefore(group).size)
        }
    }

    @Test
    fun decliningToRejoin_goesOut_theMessageBeforeTheFile() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this, realMessageSender = true)
            val group = fixture.group(admins = listOf(alice), localTags = listOf(ChatProtocol.ConversationLeftTag))

            service.declineRejoin(group)

            assertEquals(1, fixture.emptied().messagesBefore(group).size)
        }
    }

    @Test
    fun removing_goesOut_withWhatWasWrittenBeforeAndAfter() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this, realMessageSender = true)
            val group = fixture.group(admins = listOf(fixture.testDomain))

            val before = fixture.send(group, "before")
            service.updateGroupMembers(group, remove = listOf(OdinId(alice), OdinId(bob)))
            val after = fixture.send(group, "after")

            val sent = fixture.emptied()
            assertTrue(sent.containsAll(listOf(before, after)))
            assertTrue(sent.messagesBefore(group).size >= 2, "both removals go before the file")
        }
    }

    @Test
    fun removingAfterARenameAndAnAddition_goesOut() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this, realMessageSender = true)
            val group = fixture.group(admins = listOf(fixture.testDomain))

            service.updateConversation(group, title = "renamed")
            fixture.send(group, "waits for the file")
            service.updateGroupMembers(group, add = listOf(OdinId("dave.test")), remove = listOf(OdinId(alice)))
            service.updateGroupMembers(group, remove = listOf(OdinId(bob)))

            fixture.emptied()
        }
    }
}
