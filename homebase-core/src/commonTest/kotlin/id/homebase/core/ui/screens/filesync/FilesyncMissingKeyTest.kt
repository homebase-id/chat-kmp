package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.core.privatedrive.PrivateDriveState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
class FilesyncMissingKeyTest {

    // As a listing throws it: the missing key is the cause, not the exception.
    private val noKey = FileDecryptionException.KeyHeaderDecryptionFailed(FileDecryptionException.NoDriveKey(Uuid.random()))

    private var reads = 0
    private var reloads = 0
    private var opens = CompletableDeferred(false)

    private fun CoroutineScope.missingKey() = MissingKeyRead(this, { reads++; opens }, onOpened = { reloads++ })

    @Test
    fun aListingThatFailedForWantOfTheKeyReadsTheGrantsOnceAFailure() = runTest {
        val missingKey = backgroundScope.missingKey()

        missingKey.read(noKey, knownLocked = false)
        missingKey.read(noKey, knownLocked = false)
        assertEquals(1, reads)
        assertEquals(0, reloads, "still locked: the banner says to sign in")

        missingKey.reset()
        missingKey.read(noKey, knownLocked = false)
        assertEquals(2, reads)
    }

    @Test
    fun anyOtherFailureReadsNothing() = runTest {
        backgroundScope.missingKey().read(IllegalStateException("offline"), knownLocked = false)

        assertEquals(0, reads)
    }

    @Test
    fun aKeyThatCameListsTheFolderAgain() = runTest {
        opens = CompletableDeferred(true)

        backgroundScope.missingKey().read(noKey, knownLocked = false)

        assertEquals(1, reloads)
    }

    @Test
    fun theSpinnerWaitsFiveSecondsAtMostAndAKeyThatComesLaterStillListsTheFolder() = runTest {
        opens = CompletableDeferred()
        val missingKey = backgroundScope.missingKey()

        missingKey.read(noKey, knownLocked = false)
        assertEquals(5_000, currentTime)
        assertEquals(0, reloads)

        opens.complete(true)
        runCurrent()
        assertEquals(1, reloads)
    }

    // The screen already says to sign in, and lists again by itself when the drive stops being locked.
    @Test
    fun aDriveKnownToBeLockedIsReadWithoutWaitingOrListingTwice() = runTest {
        opens = CompletableDeferred()

        backgroundScope.missingKey().read(noKey, knownLocked = true)
        assertEquals(0, currentTime)
        assertEquals(1, reads)

        opens.complete(true)
        runCurrent()
        assertEquals(0, reloads)
    }

    @Test
    fun askingAgainWhileAReadIsStillRunningWaitsOnThatOne() = runTest {
        opens = CompletableDeferred()
        val missingKey = backgroundScope.missingKey()
        missingKey.read(noKey, knownLocked = false)

        missingKey.reset()
        val again = launch { missingKey.read(noKey, knownLocked = false) }
        runCurrent()
        opens.complete(true)
        again.join()

        assertEquals(1, reads)
        assertEquals(1, reloads)
    }

    // Tapping another folder cancels the load that was waiting: the read must still finish, or nothing says to sign in.
    @Test
    fun aLoadCancelledWhileItWaitsLeavesTheReadRunning() = runTest {
        opens = CompletableDeferred()
        val missingKey = backgroundScope.missingKey()
        val load = launch { missingKey.read(noKey, knownLocked = false) }
        runCurrent()

        load.cancelAndJoin()
        opens.complete(true)
        runCurrent()

        assertEquals(1, reads)
        assertEquals(1, reloads)
    }

    @Test
    fun theRetryGoesOnlyForAMissingKeyWithTheBannerToSignInFrom() {
        val locked = PrivateDriveState(needsSignIn = true)
        assertTrue(FilesyncUiState(loadFailed = true, keyMissing = true, privateDrive = locked).signInNotRetry)
        assertFalse(FilesyncUiState(loadFailed = true, keyMissing = false, privateDrive = locked).signInNotRetry, "a lost connection on a locked drive")
        assertFalse(FilesyncUiState(loadFailed = true, keyMissing = true).signInNotRetry, "no banner yet: trying again reads the grants again")
        assertFalse(FilesyncUiState(loadFailed = true).signInNotRetry)
    }
}
