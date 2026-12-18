package id.homebase.photobase.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.KeyHeader
import kotlin.test.assertNotEquals
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.client.drives.upload.PayloadCopy
import id.homebase.api.client.drives.upload.CreateFileResult
import id.homebase.api.client.drives.upload.CopyFileRequest
import id.homebase.api.client.drives.upload.CopyFileOutcome
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.ClientException
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OUTBOX_BULK_PRIORITY
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.chat.moments.MomentCopyItem
import id.homebase.chat.moments.MomentCopyOutcome
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.PhotobaseRecord
import id.homebase.photobase.gallery.AlbumKind
import id.homebase.photobase.gallery.PhotoAlbums
import id.homebase.photobase.gallery.PhotoGalleryStore
import id.homebase.photobase.gallery.PhotoMoveServer
import id.homebase.photobase.gallery.PhotoMover
import id.homebase.photobase.gallery.galleryTestFile
import id.homebase.photobase.gallery.galleryItem
import id.homebase.photobase.ui.toAttachment
import id.homebase.api.client.drives.files.PayloadDescriptor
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem

/** PHOTOS_SYNC.md section 3.6, "The copy rules": through the real builder, upload service and Outbox queue. */
class MomentCopiesTest {
    private val workDir = File.createTempFile("momentcopies", "test").let { it.delete(); it.mkdirs(); it }
    private val fileOps: FileOperationsProvider = object : OkioFileOperationsProvider(FileSystem.SYSTEM, File(workDir, "cache").absolutePath) {
        override fun getOutboxStagingDirectory(): String = File(workDir, "outbox-temp").apply { mkdirs() }.absolutePath
    }
    private val db = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) })

    /** The Photos drive: photos by uniqueId, and those deleted from the bin for good. */
    private val photos = mutableSetOf<Uuid>()
    private val deletedForGood = mutableSetOf<Uuid>()

    /** Album records on the server, by uniqueId, with their content as readable JSON. */
    private val records = mutableMapOf<Uuid, HomebaseFile>()
    private var recordCreates = 0
    // Reads that find no album: a device that looked before another's album landed.
    private var hideRecords = 0

    @AfterTest
    fun close() {
        db.close()
        workDir.deleteRecursively()
    }

    private val record = PhotobaseRecord(
        getFileHeaderByUid = { _, uniqueId -> if (hideRecords > 0) { hideRecords--; null } else records[uniqueId] },
        uploadFile = { request ->
            val id = request.metadata.appData.uniqueId!!
            if (id in records) throw ClientException(400, OdinClientErrorCode.ExistingFileWithUniqueId, "exists", null, ProblemDetails(status = 400, title = "exists"))
            recordCreates++
            records[id] = recordFile(id, request.metadata.readable(request.keyHeader))
        },
        updateFileByUniqueId = { request -> records[request.uniqueId] = recordFile(request.uniqueId, request.metadata.readable(request.keyHeader!!)) },
        softDelete = { _, _ -> error("no record is deleted") },
    )

    private suspend fun UploadFileMetadata.readable(keyHeader: KeyHeader) = keyHeader.decrypt(Base64.decode(appData.content!!)).decodeToString()

    private fun recordFile(id: Uuid, content: String) = galleryTestFile(0).let {
        it.copy(
            fileMetadata = it.fileMetadata.copy(
                appData = it.fileMetadata.appData.copy(uniqueId = id, fileType = PhotobaseProtocol.MomentsAlbumFileType, content = content),
                payloads = emptyList(),
                versionTag = Uuid.random(),
            ),
        )
    }

    private fun CoroutineScope.copies(copyFile: (suspend (CopyFileRequest) -> CopyFileOutcome)? = null): MomentCopies {
        val outbox = OutboxSync(db, NothingSent, EventBus(), this)
        val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        val creds = CredentialsManager()
        val seeder = PayloadCacheSeeder(DriveFileProvider(http, creds, DriveFileProviderCached(http, creds, fileOps)), fileOps)
        val service = UploadService(PayloadBundleEncryptionService(fileOps, VideoPayloadProcessor(fileOps), EventBus()), outbox, NoLocalRows, seeder)
        return MomentCopies(
            fileOps = fileOps,
            ready = flowOf(true),
            readyNow = { true },
            dedupe = { ids -> OnServer(ids.filterTo(mutableSetOf()) { it in photos }, ids.filterTo(mutableSetOf()) { it in deletedForGood }) },
            albums = PhotoAlbums(
                store = PhotoGalleryStore(db, { Uuid.random() }),
                record = record,
                mover = PhotoMover(NoMoves, filesOf = { emptyList() }, binned = { emptyList() }, sync = {}),
                taggedOnServer = { emptyList() },
                changes = emptyFlow(),
                scope = this,
                sync = {},
                kind = AlbumKind.Moments,
            ),
            outboxSync = outbox,
            uploadService = service,
            scope = this,
            copyFile = copyFile,
            sourceToken = { "chat-token" },
        )
    }

    private fun item(bytes: ByteArray, album: Uuid, sourceHash: Uuid? = null, name: String = "Anna", downloads: MutableList<Uuid>? = null) = MomentCopyItem(
        albumId = album,
        albumName = name,
        sourceHash = sourceHash,
        sourceMessageId = Uuid.parse("6f1c0000-0000-4000-8000-000000000001"),
        payloadKey = "chat_web0",
        sentAtMs = 1_650_000_000_000,
        fileName = "IMG_0042.jpg",
        write = { path ->
            downloads?.add(album)
            File(path).writeBytes(bytes)
            true
        },
    )

    private suspend fun uploads(): List<UploadFileRequest> =
        db.outbox.selectUntriedByDriveAndType(PhotobaseProtocol.DriveAlias, DriveOutboxUploader.UploadNewFile).map { OutboxSerializer.decode<UploadFileRequest>(it) }

    private suspend fun tags(): Set<Pair<Uuid, Uuid>> =
        db.outbox.selectUntriedByDriveAndType(PhotobaseProtocol.DriveAlias, DriveOutboxUploader.TagUntouchedFile)
            .map { OutboxSerializer.decode<TagUntouchedFileOutboxRequest>(it) }
            .onEach { assertFalse(it.onlyIfUntouched, "beside whatever the photo's local data holds") }
            .mapTo(mutableSetOf()) { it.uniqueId to it.tags.single() }

    private suspend fun UploadFileRequest.photoContent(): PhotoContent =
        OdinSystemSerializer.deserialize<PhotoContent>(metadata.readable(keyHeader))

    private fun albumName(id: Uuid) = records[id]?.fileMetadata?.appData?.content?.let { Json.parseToJsonElement(it).jsonObject["name"]?.jsonPrimitive?.content }

    private fun idOf(bytes: ByteArray) = HashedAsset(listOf(Blake3Hasher().apply { update(bytes) }.digest())).uniqueId

    @Test
    fun aPhotoIDontHaveIsANewCopyAtTwentyKeyedByTheBytesIReceivedWithItsSourceHashBeside() = runTest {
        val bytes = jpeg(64, 48)
        val (album, sourceHash) = List(2) { Uuid.random() }

        val outcome = backgroundScope.copies().copy(item(bytes, album, sourceHash))

        assertEquals(MomentCopyOutcome.Copied, outcome)
        val upload = uploads().single()
        val appData = upload.metadata.appData
        assertEquals(idOf(bytes), appData.uniqueId, "the BLAKE3 of the bytes received, as Photos keys any photo")
        assertEquals(ArchivalStatus(PhotobaseProtocol.FromAppStatus), appData.archivalStatus, "out of the timeline")
        assertEquals(PhotobaseProtocol.PhotoFileType, appData.fileType)
        assertEquals(1_650_000_000_000, appData.userDate, "no capture time in a chat photo: when it was sent")
        assertEquals(sourceHash, upload.photoContent().sourceHash)
        assertEquals(PhotobaseProtocol.ImagePayloadKey, upload.payloads.single().key)
        assertTrue(upload.sealDescriptorContent)
        assertTrue(upload.existingFileIsSuccess, "another device's copy of it counts as this one")
        assertEquals(setOf(idOf(bytes) to album), tags())
        assertEquals("Anna", albumName(album))
    }

    @Test
    fun aPhotoMyLibraryHasBySourceHashIsTaggedNotCopiedAndNotEvenDownloaded() = runTest {
        val bytes = jpeg(64, 48)
        val (album, mine) = List(2) { Uuid.random() }
        photos += mine
        val downloads = mutableListOf<Uuid>()

        val outcome = backgroundScope.copies().copy(item(bytes, album, sourceHash = mine, downloads = downloads))

        assertEquals(MomentCopyOutcome.Tagged, outcome)
        assertTrue(uploads().isEmpty())
        assertTrue(downloads.isEmpty())
        assertEquals(setOf(mine to album), tags())
    }

    @Test
    fun myOwnMomentSharedFromPhotosFindsEachItemByItsPhotosIdAndIsNeitherDownloadedNorCopied() = runTest {
        val album = Uuid.random()
        val shared = listOf(
            galleryItem().copy(uniqueId = Uuid.random()),
            galleryItem().copy(uniqueId = Uuid.random(), payload = PayloadDescriptor(key = PhotobaseProtocol.VideoPayloadKey, contentType = "video/mp4")),
        )
        photos += shared.mapNotNull { it.uniqueId }
        val downloads = mutableListOf<Uuid>()
        val copies = backgroundScope.copies()

        val outcomes = shared.map { item ->
            val sourceHash = item.toAttachment("/unused").sourceHash
            copies.copy(item(jpeg(64, 48), album, sourceHash = sourceHash, downloads = downloads))
        }

        assertEquals(listOf(MomentCopyOutcome.Tagged, MomentCopyOutcome.Tagged), outcomes)
        assertTrue(uploads().isEmpty(), "no second copy in my own library")
        assertTrue(downloads.isEmpty())
        assertEquals(shared.mapTo(mutableSetOf()) { it.uniqueId!! to album }, tags())
    }

    @Test
    fun theSamePhotoFromASecondChatGetsASecondAlbumTagAndNoSecondCopy() = runTest {
        val bytes = jpeg(64, 48)
        val (family, trip, hash) = List(3) { Uuid.random() }
        val copies = backgroundScope.copies()

        assertEquals(MomentCopyOutcome.Copied, copies.copy(item(bytes, family, hash, name = "Family")))
        photos += idOf(bytes)
        assertEquals(MomentCopyOutcome.Tagged, copies.copy(item(bytes, trip, hash, name = "Japan 26")))

        assertEquals(1, uploads().size)
        assertEquals(setOf(idOf(bytes) to family, idOf(bytes) to trip), tags())
        assertEquals("Family", albumName(family))
        assertEquals("Japan 26", albumName(trip))
    }

    @Test
    fun anOlderSenderWithNoHashStillGetsACopy() = runTest {
        val bytes = jpeg(64, 48)
        val album = Uuid.random()

        val outcome = backgroundScope.copies().copy(item(bytes, album, sourceHash = null))

        assertEquals(MomentCopyOutcome.Copied, outcome)
        assertNull(uploads().single().photoContent().sourceHash)
        assertEquals(setOf(idOf(bytes) to album), tags())
    }

    @Test
    fun aCopyDeletedForGoodBeforeIsntMadeAgain() = runTest {
        val bytes = jpeg(64, 48)
        deletedForGood += idOf(bytes)

        assertEquals(MomentCopyOutcome.Skipped, backgroundScope.copies().copy(item(bytes, Uuid.random())))
        assertTrue(uploads().isEmpty())
        assertTrue(tags().isEmpty())
        assertTrue(records.isEmpty(), "no album for nothing")
    }

    @Test
    fun aSourceHashDeletedForGoodFromMyPhotosIsntCopiedAgain() = runTest {
        val bytes = jpeg(64, 48)
        val mine = Uuid.random()
        deletedForGood += mine
        val downloads = mutableListOf<Uuid>()

        assertEquals(MomentCopyOutcome.Skipped, backgroundScope.copies().copy(item(bytes, Uuid.random(), sourceHash = mine, downloads = downloads)))
        assertTrue(downloads.isEmpty())
        assertTrue(uploads().isEmpty())
    }

    @Test
    fun aVideoIsKeyedTheSameOnEveryDeviceWhateverItsRemux() {
        val hash = Uuid.random()
        val received = List(2) { Uuid.random() }
        val withHash = item(ByteArray(0), Uuid.random(), sourceHash = hash)
        val noHash = item(ByteArray(0), Uuid.random())

        val derived = received.map { momentCopyUniqueId(noHash, BackupMediaType.Video, it) }
        assertEquals(1, derived.distinct().size)
        assertTrue(derived[0] !in received)
        assertEquals(derived, received.map { momentCopyUniqueId(withHash, BackupMediaType.Video, it) }, "never the sender's backup id")
        assertTrue(derived[0] != momentCopyUniqueId(noHash.copy(payloadKey = "chat_web1"), BackupMediaType.Video, received[0]))
        assertEquals(received[0], momentCopyUniqueId(withHash, BackupMediaType.Image, received[0]), "a photo keeps its bytes' id")
    }

    @Test
    fun anAlbumTagWaitsForAHeartStillQueuedForTheSamePhoto() = runTest {
        val (hearted, plain) = List(2) { Uuid.random() }
        photos += listOf(hearted, plain)
        val heart = TagUntouchedFileOutboxRequest(PhotobaseProtocol.DriveAlias, hearted, listOf(PhotobaseProtocol.FavoriteTag))
        OutboxSync(db, NothingSent, EventBus(), backgroundScope).tryEnqueue(heart, OUTBOX_BULK_PRIORITY, sendNow = false)
        val copies = backgroundScope.copies()
        val album = Uuid.random()

        copies.copy(item(jpeg(8, 8), album, sourceHash = hearted))
        copies.copy(item(jpeg(8, 8), album, sourceHash = plain))

        val heartRow = OutboxSync.tagUntouchedFileKey(hearted, listOf(PhotobaseProtocol.FavoriteTag))
        assertEquals(heartRow, db.outbox.selectByDriveAndUnique(PhotobaseProtocol.DriveAlias, OutboxSync.tagUntouchedFileKey(hearted, listOf(album)))?.dependencyUniqueId)
        assertEquals(plain, db.outbox.selectByDriveAndUnique(PhotobaseProtocol.DriveAlias, OutboxSync.tagUntouchedFileKey(plain, listOf(album)))?.dependencyUniqueId)
    }

    @Test
    fun anAlbumAlreadyThereKeepsItsNameAsCopiesComeIn() = runTest {
        val bytes = jpeg(64, 48)
        val chat = Uuid.random()
        val copies = backgroundScope.copies()
        copies.copy(item(bytes, chat, name = "Summer Holiday"))
        val version = records.getValue(chat).fileMetadata.versionTag

        copies.copy(item(jpeg(32, 32), chat, name = "Summer Holiday Japan 26"))

        assertEquals("Summer Holiday", albumName(chat), "a chat's rename names it, not a copy")
        assertEquals(version, records.getValue(chat).fileMetadata.versionTag)
        assertEquals("Japan", copies.storedName("  Japan "))
    }

    @Test
    fun aFileThatIsntAPhotoOrVideoIsSkipped() = runTest {
        assertEquals(MomentCopyOutcome.Skipped, backgroundScope.copies().copy(item("not a photo".encodeToByteArray(), Uuid.random())))
        assertTrue(uploads().isEmpty())
    }

    @Test
    fun aFailedDownloadIsTriedAgainLater() = runTest {
        val failing = item(jpeg(64, 48), Uuid.random()).copy(write = { false })

        assertFailsWith<MomentCopyFailedException> { backgroundScope.copies().copy(failing) }
        assertTrue(uploads().isEmpty())
    }

    @Test
    fun twoDevicesCopyingAtOnceTagIntoTheSameAlbum() = runTest {
        val bytes = jpeg(64, 48)
        val chat = Uuid.random()
        val phone = backgroundScope.copies()
        val laptop = backgroundScope.copies()

        phone.copy(item(bytes, chat))
        // The laptop read before the phone's album landed, so it makes one too.
        hideRecords = 2
        laptop.copy(item(bytes, chat))

        assertEquals(1, records.size, "the chat's id is the album's on every device")
        assertEquals(1, recordCreates, "the second device's create finds the first's and updates it")
        assertEquals("Anna", albumName(chat))
        assertEquals(setOf(idOf(bytes) to chat), tags())
    }

    @Test
    fun aRenameRenamesTheAlbumAndNeverMakesOneThatsGone() = runTest {
        val bytes = jpeg(64, 48)
        val (group, gone) = List(2) { Uuid.random() }
        val copies = backgroundScope.copies()
        copies.copy(item(bytes, group, name = "Summer Holiday"))

        copies.rename(group, "Summer Holiday Japan 26")
        copies.rename(gone, "Nobody")

        assertEquals("Summer Holiday Japan 26", albumName(group))
        assertNull(records[gone])
    }

    private object NoMoves : PhotoMoveServer {
        override suspend fun setArchivalStatus(status: ArchivalStatus, files: List<FileVersionTag>) = error("no moves")

        override suspend fun softDelete(files: List<FileVersionTag>) = error("no deletes")

        override suspend fun setLocalTag(tag: Uuid, on: Boolean, fileIds: List<Uuid>) = error("tags go through the Outbox")

        override suspend fun header(fileId: Uuid): HomebaseFile? = null
    }

    private object NothingSent : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) = error("the queue is read, not sent")
    }

    private val momentId = Uuid.parse("6f1c0000-0000-4000-8000-0000000000aa")

    private fun stored(payload: PayloadDescriptor, encrypted: Boolean = true, others: List<PayloadDescriptor> = listOf(payload)) = StoredMomentCopy(
        momentId = momentId,
        sourceDriveId = Uuid.random(),
        sourceFileId = Uuid.random(),
        fileKey = KeyHeader.newRandom16(),
        isEncrypted = encrypted,
        payload = payload,
        others = others,
        userDateMs = 1_530_000_000_000,
        content = PhotoContent(latitude = 52.1, longitude = 4.3),
        tiny = null,
    )

    private val photo = PayloadDescriptor(key = "mmt_0", contentType = "image/jpeg", iv = Base64Bytes(ByteArray(16) { 1 }), descriptorContent = "IMG_1.jpg")

    private fun fallback(bytes: ByteArray, album: Uuid) = item(bytes, album).copy(payloadKey = photo.key, sourceMessageId = momentId, sourceHash = null)

    @Test
    fun anOldMomentsIdIsItsMomentAndPayloadNeverItsBytes() {
        assertEquals(oldMomentUniqueId(momentId, "mmt_0"), oldMomentUniqueId(momentId, "mmt_0"))
        assertNotEquals(oldMomentUniqueId(momentId, "mmt_0"), oldMomentUniqueId(momentId, "mmt_1"))
        assertNotEquals(oldMomentUniqueId(momentId, "mmt_0"), oldMomentUniqueId(Uuid.random(), "mmt_0"))
    }

    @Test
    fun anEncryptedOldMomentIsCopiedOnTheServerAndNeverDownloaded() = runTest {
        val album = Uuid.random()
        val sent = mutableListOf<CopyFileRequest>()
        val downloads = mutableListOf<Uuid>()
        val copies = backgroundScope.copies { request -> sent += request; CopyFileOutcome.Created(created()) }

        val outcome = copies.copyOldMoment(stored(photo), item(jpeg(64, 48), album, downloads = downloads))

        assertEquals(MomentCopyOutcome.Copied, outcome)
        assertTrue(downloads.isEmpty())
        assertTrue(uploads().isEmpty())
        val request = sent.single()
        val id = oldMomentUniqueId(momentId, photo.key)
        assertEquals(PhotobaseProtocol.DriveAlias, request.driveId)
        assertEquals(id, request.metadata.appData.uniqueId)
        assertEquals(ArchivalStatus(PhotobaseProtocol.FromAppStatus), request.metadata.appData.archivalStatus)
        assertEquals(PhotobaseProtocol.ImageDataType, request.metadata.appData.dataType)
        assertEquals(1_530_000_000_000, request.metadata.appData.userDate)
        assertEquals(listOf(PayloadCopy(photo.key, PhotobaseProtocol.ImagePayloadKey, "IMG_1.jpg")), request.payloads)
        assertEquals("chat-token", request.sourceToken)
        assertTrue(request.sealDescriptorContent)
        assertEquals(setOf(id to album), tags())
    }

    @Test
    fun aVideoBecomesVideoMainAndBringsThePlaylistItNames() = runTest {
        val sent = mutableListOf<CopyFileRequest>()
        val video = PayloadDescriptor(
            key = "mmt_1",
            contentType = "video/mp4",
            iv = Base64Bytes(ByteArray(16) { 2 }),
            descriptorContent = """{"v":1,"k":"v","vd":{"seg":1,"p":"pls_mmt_1"}}""",
        )
        val playlist = PayloadDescriptor(key = "pls_mmt_1", contentType = "application/vnd.apple.mpegurl")
        val copies = backgroundScope.copies { request -> sent += request; CopyFileOutcome.Created(created()) }

        copies.copyOldMoment(stored(video, others = listOf(video, playlist)), item(jpeg(8, 8), Uuid.random()))

        val request = sent.single()
        assertEquals(PhotobaseProtocol.VideoDataType, request.metadata.appData.dataType)
        assertEquals(listOf(video.key to PhotobaseProtocol.VideoPayloadKey, playlist.key to playlist.key), request.payloads!!.map { it.sourcePayloadKey to it.targetPayloadKey })
    }

    @Test
    fun aServerWithoutTheCopyDownloadsUnderTheSameId() = downloadsAfter(CopyFileOutcome.Unsupported)

    @Test
    fun aSourceTheServerRefusesDownloadsUnderTheSameId() = downloadsAfter(CopyFileOutcome.Refused(ForbiddenException(null)))

    private fun downloadsAfter(answer: CopyFileOutcome) = runTest {
        val album = Uuid.random()
        val copies = backgroundScope.copies { answer }

        val outcome = copies.copyOldMoment(stored(photo), fallback(jpeg(64, 48), album))

        assertEquals(MomentCopyOutcome.Copied, outcome)
        val id = oldMomentUniqueId(momentId, photo.key)
        assertEquals(id, uploads().single().metadata.appData.uniqueId, "the server copy's id, not the bytes'")
        assertEquals(setOf(id to album), tags())
    }

    @Test
    fun anUnencryptedOldMomentIsNeverOfferedToTheServerCopy() = runTest {
        var asked = false
        val copies = backgroundScope.copies { asked = true; CopyFileOutcome.Unsupported }

        copies.copyOldMoment(stored(photo, encrypted = false), fallback(jpeg(64, 48), Uuid.random()))

        assertFalse(asked, "the server copies encrypted to encrypted only")
        assertEquals(oldMomentUniqueId(momentId, photo.key), uploads().single().metadata.appData.uniqueId)
    }

    @Test
    fun oneAlreadyInPhotosIsLeftAsItIsWithoutAnotherTag() = runTest {
        val id = oldMomentUniqueId(momentId, photo.key)
        val copies = backgroundScope.copies { CopyFileOutcome.Exists }

        assertEquals(MomentCopyOutcome.Skipped, copies.copyOldMoment(stored(photo), fallback(jpeg(8, 8), Uuid.random())), "another device's, copied just now")
        photos += id
        assertEquals(MomentCopyOutcome.Skipped, copies.copyOldMoment(stored(photo), fallback(jpeg(8, 8), Uuid.random())))
        deletedForGood += id
        assertEquals(MomentCopyOutcome.Skipped, copies.copyOldMoment(stored(photo), fallback(jpeg(8, 8), Uuid.random())))
        assertTrue(tags().isEmpty(), "album edits made elsewhere stay")
        assertTrue(uploads().isEmpty())
    }

    private fun created() = CreateFileResult(fileId = Uuid.random(), driveId = PhotobaseProtocol.DriveAlias, globalTransitId = Uuid.random(), newVersionTag = Uuid.random())
}
