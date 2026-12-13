package id.homebase.core.privatedrive

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.youauth.SignInAgainResult
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SetUpEndedTest {
    private val results = MutableSharedFlow<SignInAgainResult>(extraBufferCapacity = 4)
    private val events = MutableSharedFlow<BackendEvent>(replay = 1, extraBufferCapacity = 4)

    @Test
    fun aCancelFromBeforeTheSetUpDoesNotEndIt() = runTest {
        events.emit(BackendEvent.PermissionsExtensionCanceled(SET_UP_REQUESTER))
        val ended = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        assertFalse(ended.isCompleted, "the replayed cancel is an earlier Set up's")

        results.emit(SignInAgainResult("mine", signedIn = true))
        assertTrue(ended.await())
    }

    @Test
    fun anotherSignInsResultDoesNotEndIt() = runTest {
        val ended = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        results.emit(SignInAgainResult("dropped-older-one", signedIn = false))
        runCurrent()
        assertFalse(ended.isCompleted)

        results.emit(SignInAgainResult("mine", signedIn = true))
        assertTrue(ended.await())
    }

    @Test
    fun itEndsFalseWhenCancelledNowOrWhenItsSignInLeavesTheAppOut() = runTest {
        val cancelled = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        events.emit(BackendEvent.PermissionsExtensionCanceled(SET_UP_REQUESTER))
        assertFalse(cancelled.await())

        val withoutTheApp = async { setUpEnded("again", results, events, signedIn = { false }) { true } }
        runCurrent()
        results.emit(SignInAgainResult("again", signedIn = true))
        assertFalse(withoutTheApp.await(), "signed in again, but the app's sign-in isn't there")
    }

    @Test
    fun aSignInThatCannotStartEndsItAtOnce() = runTest {
        var started = 0
        assertFalse(setUpEnded("mine", results, events, signedIn = { true }) { started++; false })
        assertEquals(1, started)
    }
}
