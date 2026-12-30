package id.homebase.chat.services.convo

import id.homebase.chat.conversationlist.ConversationListViewModel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Without active credentials, as after a sign-out, `ensureNoteToSelfExists()` throws: the step has to contain it. */
class NoteToSelfBootstrapCrashTest {

    @Test
    fun ensureNoteToSelfExists_withoutCredentials_throws() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            fixture.credentialsManager.removeActiveCredentials()

            val ex = assertFailsWith<IllegalStateException> {
                service.ensureNoteToSelfExists()
            }
            assertTrue(
                ex.message?.contains("No active credentials") == true,
                "expected the requireActiveDomain() guard to be the thrower, was: ${ex.message}",
            )
        }
    }

    @Test
    fun theStepContainsIt() = runTest {
        ConversationListViewModel.ensureNoteToSelfAfterSync(flowOf(true), flowOf(ConversationsData(dataReady = true))) {
            throw IllegalStateException("No active credentials set")
        }
    }
}
