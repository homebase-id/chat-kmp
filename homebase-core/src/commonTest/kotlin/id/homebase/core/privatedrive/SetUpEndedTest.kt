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

class SetUpEndedTest {
    private val results = MutableSharedFlow<SignInAgainResult>(extraBufferCapacity = 4)
    private val events = MutableSharedFlow<BackendEvent>(replay = 1, extraBufferCapacity = 4)

    @Test
    fun aCancelFromBeforeTheSetUpDoesNotEndIt() = runTest {
        events.emit(BackendEvent.PermissionsExtensionCanceled(setUpRequester("mine")))
        val ended = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        assertFalse(ended.isCompleted, "the replayed cancel is an earlier Set up's")

        results.emit(SignInAgainResult("mine", signedIn = true))
        assertEquals(SetUpOutcome.SignedIn, ended.await())
    }

    @Test
    fun anotherSignInsResultDoesNotEndIt() = runTest {
        val ended = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        results.emit(SignInAgainResult("dropped-older-one", signedIn = false))
        runCurrent()
        assertFalse(ended.isCompleted)

        results.emit(SignInAgainResult("mine", signedIn = true))
        assertEquals(SetUpOutcome.SignedIn, ended.await())
    }

    @Test
    fun itEndsCancelledOrFailedWhenItsSignInLeavesTheAppOut() = runTest {
        val cancelled = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        events.emit(BackendEvent.PermissionsExtensionCanceled(setUpRequester("someone-elses")))
        runCurrent()
        assertFalse(cancelled.isCompleted, "another Set up's cancel")
        events.emit(BackendEvent.PermissionsExtensionCanceled(setUpRequester("mine")))
        assertEquals(SetUpOutcome.Cancelled, cancelled.await())

        val withoutTheApp = async { setUpEnded("again", results, events, signedIn = { false }) { true } }
        runCurrent()
        results.emit(SignInAgainResult("again", signedIn = true))
        assertEquals(SetUpOutcome.Failed, withoutTheApp.await(), "signed in again, but the app's sign-in isn't there")
    }

    @Test
    fun replacedByANewerSignInItEndsQuietly() = runTest {
        val ended = async { setUpEnded("mine", results, events, signedIn = { true }) { true } }
        runCurrent()
        results.emit(SignInAgainResult("mine", signedIn = false, dropped = true))
        assertEquals(SetUpOutcome.Cancelled, ended.await())
    }

    @Test
    fun aSignInThatCannotStartEndsItAtOnce() = runTest {
        var started = 0
        assertEquals(SetUpOutcome.Failed, setUpEnded("mine", results, events, signedIn = { true }) { started++; false })
        assertEquals(1, started)
    }
}
