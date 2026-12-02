package id.homebase.upload

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.api.platform.BackgroundExecutionAssertion
import id.homebase.api.platform.HeldBackgroundExecution
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OUTBOX_BULK_PRIORITY
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** A send leaving the foreground mid-way: one background window covers processing, the enqueue and the upload of its row. */
class UploadSendWindowTest {
    private val db = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) } })
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
    // The outbox's queries hop to a real IO thread, so tests wait on signals, not on the test scheduler.
    private val outboxScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val driveId = Uuid.random()
    private val windows = mutableListOf<Window>()

    @AfterTest
    fun close() {
        runBlocking { outboxScope.coroutineContext.job.cancelAndJoin() }
        db.close()
        http.close()
    }

    private class Window(val title: String?) : BackgroundExecutionAssertion {
        val ended = CompletableDeferred<Unit>()
        val progress = mutableListOf<Float>()
        override fun end() { ended.complete(Unit) }
        override fun reportProgress(fraction: Float) { progress += fraction }
    }

    private class Encryptor : PayloadBundleEncryptor {
        var heldWhileProcessing: BackgroundExecutionAssertion? = null
        override suspend fun stageBundle(uniqueId: Uuid, bundle: PayloadBundle?, scope: CoroutineScope) = bundle ?: EMPTY_BUNDLE
        override suspend fun discard(bundle: PayloadBundle) = Unit
        override suspend fun encryptBundle(uniqueId: Uuid, bundle: PayloadBundle?, aesKey: SecureByteArray, scope: CoroutineScope, hashes: ContentHashes?): PayloadBundle {
            heldWhileProcessing = currentCoroutineContext()[HeldBackgroundExecution]?.assertion
            bundle!!.payloads.forEach {
                heldWhileProcessing?.reportProgress(0.5f)
                heldWhileProcessing?.reportProgress(1f)
            }
            return PayloadBundle(bundle!!.payloads.map { it.copy(isPreEncrypted = true) }, emptyList(), emptyList())
        }
    }

    private inner class Uploader(private val finishes: Boolean = true) : OutboxUploader {
        val windowOpenAtStart = CompletableDeferred<Boolean>()
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            windowOpenAtStart.complete(!windows.single().ended.isCompleted)
            if (!finishes) awaitCancellation()
        }
    }

    private fun service(uploader: OutboxUploader, encryptor: PayloadBundleEncryptor = Encryptor(), online: Boolean = true) = UploadService(
        encryptor = encryptor,
        outboxSync = OutboxSync(db, uploader, EventBus(), outboxScope).also { it.setOnline(online) },
        optimisticWriter = RecordingOptimisticWriter(),
        payloadCacheSeeder = JvmFileOperationsProvider().let { fileOps ->
            RecordingSeeder(DriveFileProvider(http, CredentialsManager(), DriveFileProviderCached(http, CredentialsManager(), fileOps)), fileOps)
        },
        beginSendWindow = { title -> Window(title).also { windows += it } },
    )

    private fun spec(priority: Long = 1, contentType: String = "video/mp4", uniqueId: Uuid = Uuid.random(), after: Uuid? = null, videos: Int = 1): MediaUploadSpec {
        return MediaUploadSpec(
            driveId = driveId,
            uniqueId = uniqueId,
            keyHeader = KeyHeader.newRandom16(),
            bundle = PayloadBundle(List(videos) { PayloadFile(key = "pay_$it", filePath = "src", contentType = contentType) }, emptyList(), emptyList()),
            metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = true, appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = 1, userDate = 0)),
            writeOptimistic = false,
            seedCache = false,
            priority = priority,
            dependencyUniqueId = after,
        )
    }

    private suspend fun <T> CompletableDeferred<T>.within() = withTimeout(10.seconds) { await() }

    @Test
    fun aVideoSendHoldsOneWindowFromProcessingToTheEndOfItsUpload() = runBlocking {
        val encryptor = Encryptor()
        val uploader = Uploader(finishes = false)

        assertIs<UploadOutcome.Enqueued>(service(uploader, encryptor).upload(spec(), this))

        val window = windows.single()
        assertEquals(UploadService.SENDING_VIDEO, window.title, "a transcode needs the continued-processing window")
        assertNotNull(encryptor.heldWhileProcessing, "the transcode reports into the send's window instead of opening its own")
        assertTrue(uploader.windowOpenAtStart.within(), "queued is not sent: the upload runs inside the window")
        assertFalse(window.ended.isCompleted, "the window stays open while the upload runs")
        assertTrue(window.progress.zipWithNext().all { (a, b) -> b >= a }, "progress only moves forward: ${window.progress}")
    }

    @Test
    fun theWindowEndsWithTheUpload() = runBlocking {
        val uploader = Uploader()

        assertIs<UploadOutcome.Enqueued>(service(uploader).upload(spec(contentType = "image/jpeg"), this))

        assertTrue(uploader.windowOpenAtStart.within())
        windows.single().ended.within()
        assertNull(windows.single().title, "nothing to transcode: a plain window")
    }

    @Test
    fun bulkWorkOpensNoSendWindow() = runBlocking {
        assertIs<UploadOutcome.Enqueued>(service(Uploader(finishes = false)).upload(spec(priority = OUTBOX_BULK_PRIORITY), this))

        assertTrue(windows.isEmpty(), "a backup isn't anyone's send: the outbox's own window covers its drain")
    }

    @Test
    fun aSendQueuedOfflineLetsGoOfTheWindowOnceQueued() = runBlocking {
        assertIs<UploadOutcome.Enqueued>(service(Uploader(), online = false).upload(spec(), this))

        windows.single().ended.within()
    }

    @Test
    fun aSendWaitingOnAnEarlierRowLetsGoOnceTheDrainIsIdle() = runBlocking {
        val earlier = Uuid.random()
        val attempted = mutableListOf<Uuid>()
        val failsTheEarlier = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                attempted += outboxRecord.uniqueId
                if (outboxRecord.uniqueId == earlier) error("server said no")
            }
        }
        val service = service(failsTheEarlier)

        assertIs<UploadOutcome.Enqueued>(service.upload(spec(contentType = "image/jpeg", uniqueId = earlier), this))
        windows.single().ended.within()
        assertIs<UploadOutcome.Enqueued>(service.upload(spec(contentType = "image/jpeg", after = earlier), this))

        windows.last().ended.within()
        assertEquals(listOf(earlier), attempted, "the later row waits out the earlier one's backoff")
    }

    @Test
    fun twoVideosMoveTheProgressForwardThroughBoth() = runBlocking {
        assertIs<UploadOutcome.Enqueued>(service(Uploader(finishes = false)).upload(spec(videos = 2), this))

        val progress = windows.single().progress
        assertEquals(listOf(0.2f, 0.4f, 0.6f, 0.8f), progress.take(4))
    }
}
