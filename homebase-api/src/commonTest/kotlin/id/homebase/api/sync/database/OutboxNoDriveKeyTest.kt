package id.homebase.api.sync.database

import kotlin.test.assertTrue
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.AppNotSignedIn
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

/** An upload to a private drive this device has no key for yet waits for the key, however long, instead of dropping. */
class OutboxNoDriveKeyTest {
    private val driveId = Uuid.random()
    private val eventBus = EventBus()

    private class Refusing(val failure: (Outbox) -> Exception) : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            throw failure(outboxRecord)
        }
    }

    @Test
    fun anUploadWithoutTheDriveKeyWaitsUncharged() = waitsUncharged { FileDecryptionException.NoDriveKey(it.driveId) }

    // A mini-app's row while it isn't signed in here, whether the sender or a key it opens on the way finds out.
    @Test
    fun aMiniAppsRowWaitsUnchargedForItsSignIn() {
        waitsUncharged { AppNotSignedIn("location") }
        waitsUncharged { FileDecryptionException.KeyHeaderDecryptionFailed(AppNotSignedIn("location")) }
    }

    // An app's row may sit on another identity's drive: its app's sign-in sends it, a drive's doesn't.
    @Test
    fun anAppsSignInSendsTheRowsHeldForItButNotOnesBackingOff() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        val held = Uuid.random()
        val keyless = Uuid.random()
        val backingOff = Uuid.random()
        val uploader = Refusing { if (it.uniqueId == keyless) FileDecryptionException.NoDriveKey(it.driveId) else AppNotSignedIn("location") }
        runTest {
            val sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)
            sync.setOnline(true)
            for (row in listOf(held, keyless)) db.outbox.insert(driveId, row, null, priority = 1,
                uploadType = DriveOutboxUploader.UploadNewFile, json = byteArrayOf(), filePaths = null)
            val completed = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
            testScheduler.runCurrent()
            sync.send()
            advanceUntilIdle()
            completed.await()
            // Offline from here, so what's due shows instead of being sent.
            sync.setOnline(false)
            db.outbox.insert(driveId, backingOff, null, priority = 1, uploadType = DriveOutboxUploader.UploadNewFile,
                json = byteArrayOf(), filePaths = null)
            val later = UnixTimeUtc.now().addSeconds(3_600).milliseconds
            db.outbox.setNextRunTime(driveId, backingOff, later)

            val before = UnixTimeUtc.now().milliseconds
            sync.runSignInHolds(driveId)
            assertTrue(db.outbox.selectByUniqueId(keyless)!!.nextRunTime <= UnixTimeUtc.now().milliseconds, "due once its drive's sign-in landed")
            assertTrue(db.outbox.selectByUniqueId(held)!!.nextRunTime > UnixTimeUtc.now().addSeconds(60).milliseconds, "not for a drive's")

            sync.runAppSignInHolds("location")
            assertTrue(db.outbox.selectByUniqueId(held)!!.nextRunTime <= UnixTimeUtc.now().milliseconds, "due once its app signed in")
            assertTrue(db.outbox.selectByUniqueId(held)!!.nextRunTime >= before)
            assertEquals(later, db.outbox.selectByUniqueId(backingOff)?.nextRunTime, "its own wait kept")
            sync.clearCheckout(timeoutMs = 5_000)
        }
        db.closeIgnoringTeardownRace()
    }

    @Test
    fun aSignInLandingDuringTheAttemptRetriesItAtOnce() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        val page = Uuid.random()
        var attempts = 0
        lateinit var sync: OutboxSync
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                // The app signs in while the first attempt is still out; the next one still finds no sign-in, and going
                // offline then keeps the test's virtual clock from running the five-minute wait out.
                when (++attempts) {
                    1 -> sync.runAppSignInHolds("location")
                    2 -> sync.setOnline(false)
                }
                throw AppNotSignedIn("location")
            }
        }
        runTest {
            sync = OutboxSync(databaseManager = db, uploader = uploader, eventBus = eventBus, scope = backgroundScope)
            sync.setOnline(true)
            db.outbox.insert(driveId, page, null, priority = 1, uploadType = DriveOutboxUploader.UploadNewFile,
                json = byteArrayOf(), filePaths = null)
            val completed = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
            testScheduler.runCurrent()
            sync.send()
            advanceUntilIdle()
            completed.await()
            assertEquals(2, attempts, "retried at once")
            assertTrue(db.outbox.selectByUniqueId(page)!!.nextRunTime > UnixTimeUtc.now().addSeconds(60).milliseconds, "then held for its timer")
            sync.clearCheckout(timeoutMs = 5_000)
        }
        db.closeIgnoringTeardownRace()
    }

    private fun waitsUncharged(failure: (Outbox) -> Exception) {
        val db = DatabaseManager({ createInMemoryDatabase() })
        val page = Uuid.random()
        runTest {
            val sync = OutboxSync(databaseManager = db, uploader = Refusing(failure), eventBus = eventBus, scope = backgroundScope)
            sync.setOnline(true)
            db.outbox.insert(driveId, page, null, priority = 1, uploadType = DriveOutboxUploader.UploadNewFile,
                json = byteArrayOf(), filePaths = null)

            val completed = async { eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.Completed>().first() }
            testScheduler.runCurrent()
            sync.send()
            advanceUntilIdle()
            completed.await()

            assertEquals(0L, db.outbox.selectByUniqueId(page)?.checkOutCount, "still queued, no attempt charged")
            sync.clearCheckout(timeoutMs = 5_000)
        }
        db.closeIgnoringTeardownRace()
    }
}
