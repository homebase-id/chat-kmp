package id.homebase.photobase.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OUTBOX_BULK_PRIORITY
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.upload.OptimisticLocalWriter
import id.homebase.upload.PayloadBundleEncryptionService
import id.homebase.upload.PayloadCacheSeeder
import id.homebase.upload.UploadService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import okio.FileSystem

class PhotoDropsTest {
    private val workDir = File.createTempFile("photodrops", "test").let { it.delete(); it.mkdirs(); it }
    private val fileOps: FileOperationsProvider = object : OkioFileOperationsProvider(FileSystem.SYSTEM, File(workDir, "cache").absolutePath) {
        override fun getOutboxStagingDirectory(): String = File(workDir, "outbox-temp").apply { mkdirs() }.absolutePath
    }
    private val db = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) })

    /** What reached the server, as the Outbox sent it; a send succeeds, as a 4105 for a photo already there does. */
    private val sent = mutableListOf<UploadFileRequest>()
    private var serverDown = false
    private val server = object : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            check(!serverDown) { "server down" }
            assertEquals(OUTBOX_BULK_PRIORITY, outboxRecord.priority)
            sent += OutboxSerializer.decode<UploadFileRequest>(outboxRecord)
        }
    }

    @AfterTest
    fun close() {
        db.close()
        workDir.deleteRecursively()
    }

    private fun file(relative: String, bytes: ByteArray, modifiedAtMs: Long? = null) = File(workDir, relative).apply {
        parentFile.mkdirs()
        writeBytes(bytes)
        modifiedAtMs?.let { setLastModified(it) }
    }

    private fun CoroutineScope.drops(onServer: Set<Uuid> = emptySet(), drive: BackupDrive = BackupDrive.Ready): PhotoDrops {
        val bus = EventBus()
        val outbox = OutboxSync(db, server, bus, this).also { it.setOnline(true) }
        val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        val creds = CredentialsManager()
        val seeder = PayloadCacheSeeder(DriveFileProvider(http, creds, DriveFileProviderCached(http, creds, fileOps)), fileOps)
        val service = UploadService(PayloadBundleEncryptionService(fileOps, VideoPayloadProcessor(fileOps), EventBus()), outbox, NoLocalRows, seeder)
        return PhotoDrops(
            reader = null,
            fileOps = fileOps,
            settings = { BackupSettings() },
            dedupe = { ids -> OnServer(ids.filterTo(mutableSetOf()) { it in onServer }) },
            drive = drive,
            isStorageFull = { false },
            outboxSync = outbox,
            uploadService = service,
            eventBus = bus,
            scope = this,
        )
    }

    private fun dropOf(vararg files: File) = readDropped(files.toList())

    private suspend fun UploadFileRequest.photoContent(): PhotoContent =
        OdinSystemSerializer.deserialize<PhotoContent>(keyHeader.decrypt(Base64.decode(metadata.appData.content!!)).decodeToString())

    private fun digest(bytes: ByteArray) = Blake3Hasher().apply { update(bytes) }.digest()

    @Test
    fun aFilesFolderIsItsDirectorysOwnNameAndDroppedFoldersAreWalked() {
        file("Holiday 2024/a.jpg", byteArrayOf(1))
        file("Holiday 2024/Day 2/b.jpg", byteArrayOf(2))
        file("Holiday 2024/.DS_Store", byteArrayOf(3))
        file("Holiday 2024/.thumbs/c.jpg", byteArrayOf(4))
        val single = file("Camera/IMG_1.jpg", byteArrayOf(5), modifiedAtMs = 1_700_000_000_000)

        val dropped = readDropped(listOf(File(workDir, "Holiday 2024"), single))

        assertEquals(
            setOf<Pair<String, String?>>("a.jpg" to "Holiday 2024", "b.jpg" to "Day 2", "IMG_1.jpg" to "Camera"),
            dropped.files.mapTo(mutableSetOf()) { it.name to it.folder },
            "hidden files and folders are left out",
        )
        val img = dropped.files.single { it.name == "IMG_1.jpg" }
        assertEquals(single.absolutePath, img.path)
        assertEquals(1_700_000_000_000, img.modifiedAtMs)
        assertEquals(1, img.sizeBytes)
        assertEquals(0, dropped.unreadable)
    }

    @Test
    fun aDroppedLinkIsFollowedAndAnAppsPackageIsLeftOut() {
        file("Real/Trip/a.jpg", byteArrayOf(1))
        file("Real/Trip/Photos Library.photoslibrary/resources/derivatives/b.jpg", byteArrayOf(2))
        val link = File(workDir, "Trip link").toPath()
        java.nio.file.Files.createSymbolicLink(link, File(workDir, "Real/Trip").toPath())

        val dropped = readDropped(listOf(link.toFile()))

        assertEquals(listOf("a.jpg" to "Trip"), dropped.files.map { it.name to it.folder })
    }

    @Test
    fun aDroppedPhotoIsSentAsThePhonesBackupSendsIt() = runTest {
        val bytes = File("../homebase-api/src/jvmTest/resources/test_images/canon_5d_srgb.jpg").readBytes()
        val photo = file("Camera/IMG_0042.jpg", bytes, modifiedAtMs = 1_000)

        val outcome = backgroundScope.drops().add(dropOf(photo))

        assertEquals(PhotoDropOutcome.Done(added = 1, alreadyThere = 0, deletedBefore = 0, notMedia = 0, failed = 0, failure = null), outcome)
        val request = sent.single()
        val appData = request.metadata.appData
        assertEquals(HashedAsset(listOf(digest(bytes))).uniqueId, appData.uniqueId, "the same id the phone gives these bytes")
        assertEquals(PhotobaseProtocol.PhotoFileType, appData.fileType)
        assertEquals(PhotobaseProtocol.ImageDataType, appData.dataType)
        val taken = LocalDateTime(2018, 7, 2, 11, 33, 55).toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
        assertEquals(taken, appData.userDate, "the EXIF capture time, not the file's")
        assertEquals("Camera", request.photoContent().folder)
        assertTrue(request.existingFileIsSuccess)
        assertTrue(request.sealDescriptorContent)
        assertEquals(PhotobaseProtocol.ImagePayloadKey, request.payloads.single().key)
    }

    @Test
    fun aPhotoWithNoCaptureTimeIsDatedByItsFile() = runTest {
        val photo = file("Scans/scan.jpg", jpeg(64, 48), modifiedAtMs = 1_650_000_000_000)

        backgroundScope.drops().add(dropOf(photo))

        assertEquals(1_650_000_000_000, sent.single().metadata.appData.userDate)
        assertEquals("Scans", sent.single().photoContent().folder)
    }

    @Test
    fun filesThatArentPhotosOrVideosAreSkippedAndCounted() = runTest {
        val notes = file("Docs/notes.txt", "not a photo".encodeToByteArray())
        val renamed = file("Docs/fake.jpg", "nor is this".encodeToByteArray())
        val photo = file("Docs/real.jpg", jpeg(64, 48))
        // An ISO media file that isn't a video: its ftyp alone mustn't make it one.
        val song = file("Docs/song.m4a", byteArrayOf(0, 0, 0, 20) + "ftypM4A ".encodeToByteArray() + ByteArray(8))

        val outcome = backgroundScope.drops().add(dropOf(notes, renamed, photo, song))

        assertEquals(PhotoDropOutcome.Done(added = 1, alreadyThere = 0, deletedBefore = 0, notMedia = 3, failed = 0, failure = null), outcome)
        assertEquals(1, sent.size)
    }

    @Test
    fun aRedropOfWhatIsAlreadyThereSendsNothing() = runTest {
        val bytes = jpeg(64, 48)
        val photo = file("Camera/a.jpg", bytes)
        val copy = file("Backup/a copy.jpg", bytes)
        val id = HashedAsset(listOf(digest(bytes))).uniqueId

        val first = backgroundScope.drops().add(dropOf(photo, copy))
        assertEquals(PhotoDropOutcome.Done(added = 1, alreadyThere = 1, deletedBefore = 0, notMedia = 0, failed = 0, failure = null), first, "one upload for the same bytes")
        assertEquals(1, sent.size)

        val again = backgroundScope.drops(onServer = setOf(id)).add(dropOf(photo))
        assertEquals(PhotoDropOutcome.Done(added = 0, alreadyThere = 1, deletedBefore = 0, notMedia = 0, failed = 0, failure = null), again)
        assertEquals(1, sent.size, "nothing more sent")
    }

    @Test
    fun aSendTheOutboxRetriesEndsTheDropAsWaitingNotStuck() = runTest {
        serverDown = true

        val photo = file("Camera/a.jpg", jpeg(64, 48))
        val waiting = PhotoDropOutcome.Done(added = 0, alreadyThere = 0, deletedBefore = 0, notMedia = 0, failed = 0, failure = null, retrying = 1)

        assertEquals(waiting, backgroundScope.drops().add(dropOf(photo)))
        assertEquals(waiting, backgroundScope.drops().add(dropOf(photo)), "still queued from the first drop, with no verdict coming to wait for")
    }

    @Test
    fun aDriveWithNoKeyStopsTheDropBeforeAnythingIsRead() = runTest {
        val noKey = object : BackupDrive {
            override val notReady: BackupPauseReason? = BackupPauseReason.NeedsSignIn
            override suspend fun notReadyNow(): BackupPauseReason? = BackupPauseReason.NeedsSignIn
        }

        val outcome = backgroundScope.drops(drive = noKey).add(dropOf(file("Camera/a.jpg", jpeg(64, 48))))

        assertEquals(PhotoDropOutcome.Blocked(BackupPauseReason.NeedsSignIn), outcome)
        assertTrue(sent.isEmpty())
    }
}

internal object NoLocalRows : OptimisticLocalWriter {
    override suspend fun writeNewFile(
        driveId: Uuid,
        keyHeader: KeyHeader,
        unecryptedMetadata: UploadFileMetadata,
        originalRecipientCount: Int,
        fileSystemType: FileSystemType,
        payloadDescriptors: List<PayloadDescriptor>?,
        fileId: Uuid,
    ): Uuid = error("Photos writes no local row")

    override suspend fun writeUpdate(driveId: Uuid, keyHeader: KeyHeader, unecryptedMetadata: UploadFileMetadata, payloadDescriptors: List<PayloadDescriptor>?) =
        error("Photos writes no local row")

    override suspend fun removeOptimisticFile(driveId: Uuid, uniqueId: Uuid) = false
}
