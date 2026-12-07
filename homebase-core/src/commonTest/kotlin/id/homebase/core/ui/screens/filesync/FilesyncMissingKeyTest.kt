package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.drives.FileDecryptionException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
class FilesyncMissingKeyTest {

    // As a listing throws it: the missing key is the cause, not the exception.
    private val noKey = FileDecryptionException.KeyHeaderDecryptionFailed(FileDecryptionException.NoDriveKey(Uuid.random()))

    private var reads = 0
    private var reloads = 0
    private var opens = CompletableDeferred(false)

    private fun kotlinx.coroutines.CoroutineScope.missingKey() = MissingKeyRead(this, { reads++; opens.await() }, { reloads++ })

    @Test
    fun aListingThatFailedForWantOfTheKeyReadsTheGrantsOnceAFailure() = runTest {
        val missingKey = backgroundScope.missingKey()

        missingKey.read(noKey, 5.seconds)
        missingKey.read(noKey, 5.seconds)
        assertEquals(1, reads)
        assertEquals(0, reloads, "still locked: the banner says to sign in")

        missingKey.reset()
        missingKey.read(noKey, 5.seconds)
        assertEquals(2, reads)
    }

    @Test
    fun anyOtherFailureReadsNothing() = runTest {
        backgroundScope.missingKey().read(IllegalStateException("offline"), 5.seconds)

        assertEquals(0, reads)
    }

    @Test
    fun aKeyThatCameListsTheFolderAgain() = runTest {
        opens = CompletableDeferred(true)

        backgroundScope.missingKey().read(noKey, 5.seconds)

        assertEquals(1, reloads)
    }

    @Test
    fun theSpinnerWaitsNoLongerThanAskedAndTheReadGoesOn() = runTest {
        opens = CompletableDeferred()
        val missingKey = backgroundScope.missingKey()

        missingKey.read(noKey, 5.seconds)
        assertEquals(5_000, currentTime)
        assertEquals(0, reloads)

        opens.complete(true)
        runCurrent()
        assertEquals(1, reloads, "the key came late: the folder is still listed again")
    }

    @Test
    fun aDriveAlreadyKnownToBeLockedDoesNotWaitAtAll() = runTest {
        opens = CompletableDeferred()

        backgroundScope.missingKey().read(noKey, Duration.ZERO)

        assertEquals(0, currentTime)
        runCurrent()
        assertEquals(1, reads)
    }

    // Tapping another folder cancels the load that was waiting: the read must still finish, or nothing says to sign in.
    @Test
    fun aLoadCancelledWhileItWaitsLeavesTheReadRunning() = runTest {
        opens = CompletableDeferred()
        val missingKey = backgroundScope.missingKey()
        val load = launch { missingKey.read(noKey, 5.seconds) }
        runCurrent()

        load.cancelAndJoin()
        opens.complete(true)
        runCurrent()

        assertEquals(1, reads)
        assertEquals(1, reloads)
    }
}
