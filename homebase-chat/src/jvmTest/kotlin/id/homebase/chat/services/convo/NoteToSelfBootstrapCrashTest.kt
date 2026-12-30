package id.homebase.chat.services.convo

import id.homebase.chat.conversationlist.ConversationListViewModel
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Without active credentials, as after a sign-out between the sync and the step, `ensureNoteToSelfExists()` throws.
 * `ConversationListViewModel` launches the step on `viewModelScope`, which has no CoroutineExceptionHandler: uncaught,
 * the throw reaches the global crash handler and kills the app. A handler stands in for that one here.
 */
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
    fun ensureNoteToSelfExists_launchedUnguarded_escapesUncaught() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            fixture.credentialsManager.removeActiveCredentials()

            var escaped: Throwable? = null
            // Unconfined runs the body inline, so the throw (before any real suspension) is delivered by the join.
            val viewModelLikeScope =
                CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> escaped = e })

            viewModelLikeScope.launch { service.ensureNoteToSelfExists() }.join()

            assertTrue(
                escaped is IllegalStateException,
                "expected the throw to escape a launch that doesn't contain it; was: $escaped",
            )
        }
    }

    @Test
    fun theStepContainsIt() = runTest {
        ConversationServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            fixture.credentialsManager.removeActiveCredentials()

            var escaped: Throwable? = null
            val viewModelLikeScope =
                CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> escaped = e })

            viewModelLikeScope.launch {
                ConversationListViewModel.ensureNoteToSelfAfterSync(flowOf(true), flowOf(ConversationsData()), service::ensureNoteToSelfExists)
            }.join()

            assertNull(escaped, "the step must not reach the uncaught path; was: $escaped")
        }
    }
}
