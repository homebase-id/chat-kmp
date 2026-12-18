package id.homebase.photobase.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.image.MediaQuality
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.upload.PayloadBundleEncryptionService
import id.homebase.upload.PayloadCacheSeeder
import id.homebase.upload.UploadService
import io.github.vinceglb.filekit.PlatformFile
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import java.io.File
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import id.homebase.api.video.VideoWorkYieldedException
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import id.homebase.api.sync.database.OUTBOX_BULK_PRIORITY
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.update
import okio.FileSystem

class FolderImportTest {
    private val workDir = File.createTempFile("folderimport", "test").let { it.delete(); it.mkdirs(); it.canonicalFile }
    private val root = File(workDir, "Camera Roll")
    private val done = File(workDir, "Camera Roll (in Homebase)")
    private val headersRead = mutableListOf<String>()
    private var holdReadsAfter = Int.MAX_VALUE
    private val sentCount = MutableStateFlow(0)
    private val fileOps = object : OkioFileOperationsProvider(FileSystem.SYSTEM, File(workDir, "cache").absolutePath) {
        override fun getOutboxStagingDirectory(): String = File(workDir, "outbox-temp").apply { mkdirs() }.absolutePath

        override suspend fun readFileHeaderBytes(path: String, maxBytes: Int): ByteArray {
            if (headersRead.size == holdReadsAfter) sentCount.first { it > 0 }
            headersRead += path
            return super.readFileHeaderBytes(path, maxBytes)
        }
    }
    // A file, as the app's is: in memory, the import's reads and the Outbox's writes share one connection and lock each other out.
    private val db = DatabaseManager({
        JdbcSqliteDriver("jdbc:sqlite:${File(workDir, "test.db").path}", Properties().apply {
            put("journal_mode", "WAL")
            put("busy_timeout", "5000")
        })
    })

    private val sent = mutableListOf<UploadFileRequest>()
    private var serverDown = false
    private val usersSend = CompletableDeferred<Unit>()
    private lateinit var outbox: OutboxSync
    private val server = object : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            if (outboxRecord.priority < OUTBOX_BULK_PRIORITY) return usersSend.await()
            check(!serverDown) { "server down" }
            sent += OutboxSerializer.decode<UploadFileRequest>(outboxRecord)
            sentCount.update { it + 1 }
        }
    }

    private val remembered = object : FolderImportStore {
        var import: UnfinishedImport? = null
        var reads = 0

        override suspend fun read() = import.also { reads++ }

        override suspend fun write(import: UnfinishedImport?) {
            this.import = import
        }
    }

    @AfterTest
    fun close() {
        db.close()
        workDir.deleteRecursively()
    }

    private fun file(relative: String, bytes: ByteArray) = File(root, relative).apply {
        parentFile.mkdirs()
        writeBytes(bytes)
    }

    private fun id(bytes: ByteArray) = HashedAsset(listOf(Blake3Hasher().apply { update(bytes) }.digest())).uniqueId

    private fun CoroutineScope.import(onServer: OnServer = OnServer(emptySet()), settings: BackupSettings = BackupSettings()): FolderImport {
        val bus = EventBus()
        outbox = OutboxSync(db, server, bus, this).also { it.setOnline(true) }
        val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        val creds = CredentialsManager()
        val seeder = PayloadCacheSeeder(DriveFileProvider(http, creds, DriveFileProviderCached(http, creds, fileOps)), fileOps)
        val service = UploadService(PayloadBundleEncryptionService(fileOps, VideoPayloadProcessor(fileOps), EventBus()), outbox, NoLocalRows, seeder)
        return FolderImport(
            folders = DiskImportFolders,
            store = remembered,
            fileOps = fileOps,
            settings = { settings },
            dedupe = { ids -> OnServer(ids.filterTo(mutableSetOf()) { it in onServer.has }, ids.filterTo(mutableSetOf()) { it in onServer.deletedForGood }) },
            drive = BackupDrive.Ready,
            isStorageFull = { false },
            outboxSync = outbox,
            uploadService = service,
            eventBus = bus,
            scope = this,
        )
    }

    private val started = UnfinishedImport(root.path, MediaQuality.HD)

    @Test
    fun aFileMovesBesideTheFolderOnceTheServerHasItKeepingItsPath() = runTest {
        file("2019/IMG_1.jpg", jpeg(64, 48))
        remembered.import = started

        val outcome = backgroundScope.import().run(started)

        assertEquals(FolderImportOutcome.Ran(done.path, moved = 1, uploading = 0, notMedia = 0, failed = 0, failure = null), outcome)
        assertEquals(1, sent.size)
        assertTrue(File(done, "2019/IMG_1.jpg").isFile)
        assertFalse(File(root, "2019/IMG_1.jpg").exists())
        assertNull(remembered.import, "finished, so nothing is left to carry on")
    }

    @Test
    fun aFileTheOutboxIsRetryingStaysAndTheImportCarriesOn() = runTest {
        serverDown = true
        file("IMG_1.jpg", jpeg(64, 48))
        remembered.import = started

        val outcome = backgroundScope.import().run(started)

        assertEquals(FolderImportOutcome.Ran(done.path, moved = 0, uploading = 1, notMedia = 0, failed = 0, failure = null), outcome)
        assertTrue(File(root, "IMG_1.jpg").isFile)
        assertEquals(started, remembered.import)
    }

    @Test
    fun whatTheDriveHasOrDeletedForGoodMovesWithoutBeingSent() = runTest {
        val there = jpeg(64, 48)
        val deleted = jpeg(80, 60)
        file("there.jpg", there)
        file("copy of there.jpg", there)
        file("deleted.jpg", deleted)

        val outcome = backgroundScope.import(OnServer(setOf(id(there)), setOf(id(deleted)))).run(started)

        assertEquals(FolderImportOutcome.Ran(done.path, moved = 3, uploading = 0, notMedia = 0, failed = 0, failure = null), outcome)
        assertTrue(sent.isEmpty())
        assertEquals(setOf("there.jpg", "copy of there.jpg", "deleted.jpg"), done.list()!!.toSet())
    }

    @Test
    fun whatIsntAPhotoOrVideoStays() = runTest {
        file("notes.txt", "not a photo".encodeToByteArray())

        val outcome = backgroundScope.import().run(started)

        assertEquals(FolderImportOutcome.Ran(done.path, moved = 0, uploading = 0, notMedia = 1, failed = 0, failure = null), outcome)
        assertTrue(File(root, "notes.txt").isFile)
    }

    @Test
    fun aMoveNeverReplacesAFileAlreadyThere() = runTest {
        val bytes = jpeg(64, 48)
        file("IMG_1.jpg", bytes)
        File(done, "IMG_1.jpg").apply { parentFile.mkdirs(); writeBytes(byteArrayOf(9)) }

        val outcome = backgroundScope.import(OnServer(setOf(id(bytes)))).run(started)

        assertEquals(FolderImportOutcome.Ran(done.path, 0, 0, 0, 1, PhotoDropFailure.NotMoved("IMG_1.jpg")), outcome)
        assertTrue(File(root, "IMG_1.jpg").isFile)
        assertEquals(listOf<Byte>(9), File(done, "IMG_1.jpg").readBytes().toList())
    }

    @Test
    fun aRunAgainReadsOnlyWhatIsLeft() = runTest {
        val first = file("a.jpg", jpeg(64, 48))
        backgroundScope.import().run(started)
        val second = file("b.jpg", jpeg(80, 60))
        headersRead.clear()

        backgroundScope.import().run(started)

        assertEquals(listOf(second.path), headersRead)
        assertTrue(File(done, first.name).isFile && File(done, second.name).isFile)
    }

    @Test
    fun uploadsStartBeforeTheWholeFolderIsRead() = runTest {
        val files = (0..DEDUPE_BATCH).map { file("IMG_$it.jpg", jpeg(64 + it, 48)) }
        // The last file is read only once something has been sent: an import that read everything first would never get there.
        holdReadsAfter = DEDUPE_BATCH

        val outcome = backgroundScope.import().run(started) as FolderImportOutcome.Ran

        assertEquals(files.size, outcome.moved)
    }

    @Test
    fun anImportRemembersItsFolderAndTheVideoQualityItStartedWith() = runTest {
        file("IMG_1.jpg", jpeg(64, 48))
        serverDown = true
        val import = backgroundScope.import(settings = BackupSettings(videoQuality = MediaQuality.ORIGINAL))

        import.start(PlatformFile(root))
        import.outcome.filterNotNull().first()

        assertEquals(UnfinishedImport(root.absolutePath, MediaQuality.ORIGINAL), remembered.import)
    }

    @Test
    fun anImportCarriesOnOncePerSignInNotEachTimeTheGalleryOpens() = runTest {
        file("IMG_1.jpg", jpeg(64, 48))
        serverDown = true
        remembered.import = started
        val import = backgroundScope.import()

        import.resume()
        import.progress.first { it == null }
        import.resume()

        assertEquals(1, remembered.reads)
        assertEquals(started, remembered.import, "still uploading, so it's kept for the next sign-in or launch")
    }

    @Test
    fun theDoneFolderIsBesideTheFolderOrInsideADrivesRoot() {
        assertEquals(File("/photos/Camera Roll (in Homebase)").path, DiskImportFolders.doneFolderOf("/photos/Camera Roll"))
        assertEquals(File("/Completed import").path, DiskImportFolders.doneFolderOf("/"))
    }

    @Test
    fun aFolderNotThereNowKeepsTheImportForWhenItsBack() = runTest {
        remembered.import = started

        val outcome = backgroundScope.import().run(started)

        assertEquals(FolderImportOutcome.FolderMissing(root.path), outcome)
        assertEquals(started, remembered.import)
    }

    @Test
    fun copiesOfOnePhotoInDifferentBatchesAllMoveWithTheOneUpload() = runTest {
        val bytes = jpeg(64, 48)
        file("a/IMG.jpg", bytes)
        (1..DEDUPE_BATCH).forEach { file("b/IMG_$it.jpg", jpeg(64 + it, 48)) }
        file("c/copy.jpg", bytes)

        val outcome = backgroundScope.import().run(started) as FolderImportOutcome.Ran

        assertEquals(DEDUPE_BATCH + 2, outcome.moved)
        assertTrue(outcome.finished)
        assertTrue(File(done, "a/IMG.jpg").isFile && File(done, "c/copy.jpg").isFile)
    }

    @Test
    fun aSyncServicesTopFolderIsRefusedButAFolderInsideItIsNot() {
        val home = System.getProperty("user.home")
        assertEquals("OneDrive", DiskImportFolders.syncServiceOf("$home/OneDrive"))
        assertEquals("OneDrive", DiskImportFolders.syncServiceOf("$home/Library/CloudStorage/OneDrive-Personal"))
        assertEquals("OneDrive", DiskImportFolders.syncServiceOf("$home/OneDrive - Contoso"))
        assertEquals("Dropbox", DiskImportFolders.syncServiceOf("$home/Dropbox"))
        assertEquals("Dropbox", DiskImportFolders.syncServiceOf("$home/Library/CloudStorage/Dropbox"))
        assertEquals("Sync.com", DiskImportFolders.syncServiceOf("$home/Sync"))
        assertNull(DiskImportFolders.syncServiceOf("$home/OneDrive/Pictures"))
        assertNull(DiskImportFolders.syncServiceOf("$home/Pictures/Sync"))
        assertNull(DiskImportFolders.syncServiceOf(root.path))
    }

    @Test
    fun anotherFolderWaitsWhileAnImportIsUnfinishedButItsOwnFolderCarriesOn() = runTest {
        root.mkdirs()
        val other = File(workDir, "Scans").apply { mkdirs() }
        remembered.import = started
        val import = backgroundScope.import()

        assertEquals(ImportCheck.AnotherUnfinished(root.path), import.check(PlatformFile(other)))
        assertEquals(ImportCheck.Ready(done.path), import.check(PlatformFile(root)))
        remembered.import = null
        assertEquals(ImportCheck.Ready(File(workDir, "Scans (in Homebase)").path), import.check(PlatformFile(other)))
    }

    @Test
    fun theImportWaitsWhileSomeonesOwnSendUploads() = runTest {
        file("IMG_1.jpg", jpeg(64, 48))
        val import = backgroundScope.import()
        outbox.tryEnqueue(TagUntouchedFileOutboxRequest(Uuid.random(), Uuid.random(), listOf(Uuid.random())), priority = 0, sendNow = true)
        outbox.nonBulkInFlight.first { it == 1 }

        // Real time: the test clock would skip the wait's five-minute bound while this waits a real second.
        val running = async(Dispatchers.Default) { import.run(started) }
        withContext(Dispatchers.Default) { delay(1_000) }

        assertTrue(sent.isEmpty(), "nothing of the import's goes while the user's send is uploading")
        usersSend.complete(Unit)
        assertEquals(1, (running.await() as FolderImportOutcome.Ran).moved)
    }

    @Test
    fun aPhotosClipGivesWayToAVideoButWaitsItsTurnBehindAnotherClip() = runTest {
        val turns = TranscodeTurns()
        val release = CompletableDeferred<Unit>()
        val video = launch { turns.video { release.await() } }
        advanceUntilIdle()
        assertFailsWith<VideoWorkYieldedException> { turns.clip(gaveWay = false).giveWayIfBusy() }
        release.complete(Unit)
        video.join()

        val clipDone = CompletableDeferred<Unit>()
        val first = launch { turns.clip(gaveWay = false).invoke { clipDone.await(); HandOffResult.Queued } }
        runCurrent()
        val second = async { turns.clip(gaveWay = false).invoke { HandOffResult.Queued } }
        advanceTimeBy(59.seconds)
        assertFalse(second.isCompleted, "the second clip waits for the first")
        clipDone.complete(Unit)
        first.join()
        assertEquals(HandOffResult.Queued, second.await())

        val hung = launch { turns.clip(gaveWay = false).invoke { awaitCancellation() } }
        runCurrent()
        val behindAHungClip = async { runCatching { turns.clip(gaveWay = false).invoke { HandOffResult.Queued } } }
        advanceTimeBy(61.seconds)
        assertTrue(behindAHungClip.await().exceptionOrNull() is VideoWorkYieldedException, "gives way after a minute")
        hung.cancel()
    }
}
