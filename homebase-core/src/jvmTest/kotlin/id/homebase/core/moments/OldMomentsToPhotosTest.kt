package id.homebase.core.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.moments.MomentCopyItem
import id.homebase.chat.moments.MomentCopyOutcome
import id.homebase.core.TestTempDirs
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.moments.services.MediaInfo
import id.homebase.core.moments.services.MomentPostContent
import id.homebase.core.moments.services.OldMomentsToPhotos
import id.homebase.core.testPayloadReader
import id.homebase.photobase.backup.StoredMomentCopy
import id.homebase.api.file.OkioFileOperationsProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

/** UPLOADS.md section 5, old moments: what each moment gives Photos, and a run that picks up where the last one stopped. */
class OldMomentsToPhotosTest {
    private val db = DatabaseManager({ newInMemoryJdbcDriver() })
    private val copied = mutableListOf<Pair<StoredMomentCopy, MomentCopyItem>>()
    private var failOn: String? = null
    private var sends = 0
    private var ready = true
    private var asked = 0

    @AfterTest
    fun close() = db.close()

    private fun migration(): OldMomentsToPhotos {
        val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        val creds = CredentialsManager()
        val fileOps = OkioFileOperationsProvider(FileSystem.SYSTEM, TestTempDirs.create("old-moments"))
        val cache = DriveFileProviderCached(http, creds, fileOps)
        return OldMomentsToPhotos(
            databaseManager = db,
            credentialsManager = creds,
            payloadReader = testPayloadReader(http, creds, cache, fileOps, DriveFileProvider(http, creds, cache)),
            momentsMounted = flowOf(true),
            eventBus = EventBus(),
            photosSetUp = flowOf(true),
            photosReadyNow = { ready.also { asked++ } },
            copy = { stored, item ->
                if (stored.payload.key == failOn) error("offline")
                copied += stored to item
                MomentCopyOutcome.Copied
            },
            send = { sends++ },
            scope = kotlinx.coroutines.MainScope(),
        )
    }

    private val photo = PayloadDescriptor(key = "mmt_0", contentType = "image/jpeg", iv = id.homebase.api.serialization.Base64Bytes(ByteArray(16) { 3 }))
    private val video = PayloadDescriptor(key = "mmt_1", contentType = "video/mp4")
    private val playlist = PayloadDescriptor(key = "pls_mmt_1", contentType = "application/vnd.apple.mpegurl")
    private val note = PayloadDescriptor(key = "mmt_2", contentType = "application/pdf")

    private fun moment(id: Uuid = Uuid.random(), encrypted: Boolean = true, info: Map<String, MediaInfo> = emptyMap()) = HomebaseFile(
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Standard,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16) { 9 })),
        serverFileIsEncrypted = encrypted,
        fileMetadata = FileMetadata(
            created = UnixTimeUtc(1_500_000_000_000L),
            isEncrypted = encrypted,
            appData = AppFileMetaData(
                uniqueId = id,
                userDate = 1_500_000_000_000L,
                content = OdinSystemSerializer.serialize(MomentPostContent(version = 1, description = "beach", mediaInfo = info)),
            ),
            payloads = listOf(photo, video, playlist, note),
        ),
        serverMetadata = ServerMetadata(accessControlList = AccessControlList(requiredSecurityGroup = "owner")),
    )

    @Test
    fun eachPhotoAndVideoIsOneCopyIntoOldMomentsDatedByItsCapture() = runTest {
        val id = Uuid.random()
        val info = mapOf(photo.key to MediaInfo(capturedAtLocal = "2018-07-02T11:33:55", captureUtcOffsetSeconds = 7200, latitude = 52.1, longitude = 4.3, cameraModel = "iPhone 8"))

        migration().copyAll(listOf(moment(id, info = info)))

        assertEquals(listOf(photo.key, video.key), copied.map { it.first.payload.key }, "not the playlist on its own, nor a file")
        assertEquals(1, sends, "the outbox goes out once the run has queued")
        val (stored, item) = copied[0]
        assertEquals(id, stored.momentId)
        assertEquals(1_530_524_035_000L, stored.userDateMs, "11:33:55 at UTC+2")
        assertEquals(52.1, stored.content.latitude)
        assertEquals("iPhone 8", stored.content.cameraModel)
        assertEquals(7200, stored.content.utcOffsetSeconds)
        assertEquals(OldMomentsToPhotos.OLD_MOMENTS_ALBUM, item.albumId)
        assertEquals("Old Moments", item.albumName)
        assertEquals(1_500_000_000_000L, copied[1].first.userDateMs, "no capture time: the moment's date")
        assertEquals(listOf(photo, video, playlist, note), copied[1].first.others, "what a video names comes with it")
    }

    @Test
    fun aSecondRunCopiesOnlyWhatTheFirstDidnt() = runTest {
        val moments = listOf(moment(), moment())
        failOn = video.key
        migration().copyAll(moments)
        assertEquals(2, copied.size, "the photos; both videos failed")

        copied.clear()
        failOn = null
        migration().copyAll(moments)

        assertEquals(listOf(video.key, video.key), copied.map { it.first.payload.key })
        copied.clear()
        sends = 0
        migration().copyAll(moments)
        assertEquals(emptyList(), copied)
        assertEquals(0, sends, "nothing new to send")
    }

    @Test
    fun photosIsAskedWhetherItsReadyOnlyWithAMomentToCopy() = runTest {
        val moments = listOf(moment())
        migration().copyAll(emptyList())
        assertEquals(0, asked)

        ready = false
        migration().copyAll(moments)
        assertEquals(1, asked)
        assertEquals(emptyList(), copied, "not ready: left for a later run")

        ready = true
        migration().copyAll(moments)
        assertEquals(2, copied.size)
        migration().copyAll(moments)
        assertEquals(2, asked, "all copied: nothing to ask for")
    }

    @Test
    fun anUnencryptedMomentSaysSo() = runTest {
        migration().copyAll(listOf(moment(encrypted = false)))
        assertEquals(listOf(false, false), copied.map { it.first.isEncrypted })
    }
}
