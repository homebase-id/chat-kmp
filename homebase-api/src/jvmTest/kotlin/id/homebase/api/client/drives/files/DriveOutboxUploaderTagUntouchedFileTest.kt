package id.homebase.api.client.drives.files

import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerDriveUploadProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.classifyPermanentFailure
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** A file's first tags, written only while nothing has written its local data: a later change of mind stands. */
class DriveOutboxUploaderTagUntouchedFileTest {

    private val driveId = Uuid.random()
    private val fileId = Uuid.random()
    private val uniqueId = Uuid.random()
    private val tag = Uuid.random()
    private val secret = ByteArray(16) { 7 }

    private var fileThere = true
    private var answer: OdinClientErrorCode? = null
    private val batches = mutableListOf<LocalTagsBatch>()

    private val http = HttpClient(MockEngine { request ->
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        when {
            request.method == HttpMethod.Get && request.url.encodedPath.endsWith("/by-uid/$uniqueId/header") ->
                if (fileThere) respond(OdinSystemSerializer.serialize(serverHeader()), HttpStatusCode.OK, json)
                else respond("""{"title":"Not Found","status":404}""", HttpStatusCode.NotFound, headersOf("X-Odin-Version", "1.0"))

            request.url.encodedPath.endsWith("/update-local-tags-batch") -> {
                batches += OdinSystemSerializer.deserialize<LocalTagsBatch>(CryptoHelper.decryptContentAsString(request.body.toByteArray().decodeToString(), secret))
                respond(OdinSystemSerializer.serialize(PerFileBatchResult(listOf(PerFileResult(fileId, answer)))), HttpStatusCode.OK, json)
            }

            else -> error("unexpected ${request.method} ${request.url}")
        }
    })
    private val credentials = CredentialsManager()
    private lateinit var dbm: DatabaseManager

    @BeforeTest
    fun setup() = runBlocking {
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("sam.dotyou.cloud"), "token", SecureByteArray(secret.copyOf())))
        dbm = DatabaseManager({ createInMemoryDatabase() })
    }

    @AfterTest
    fun tearDown() {
        dbm.close()
        http.close()
    }

    private fun serverHeader() = ServerFile(
        fileId = fileId,
        driveId = driveId,
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Standard,
        sharedSecretEncryptedKeyHeader = EncryptedKeyHeader.empty(),
        fileMetadata = FileMetadata(appData = AppFileMetaData(uniqueId = uniqueId)),
        serverMetadata = ServerMetadata(),
    )

    private suspend fun send(onlyIfUntouched: Boolean = true) {
        val fileOps = FakeFileOperationsProvider()
        DriveOutboxUploader(
            driveUploadProvider = DriveUploadProvider(http, credentials, fileOps),
            fileProvider = DriveFileProvider(http, credentials, DriveFileProviderCached(http, credentials, fileOps)),
            operationsProvider = DriveFileOperationsProvider(http, credentials),
            reactionProvider = DriveFileGroupReactionProvider(http, credentials),
            databaseManager = dbm,
            credentialsManager = credentials,
            peerUploadProvider = PeerDriveUploadProvider(http, credentials, fileOps),
            fileHttpProvider = DriveFileHttpProvider(http, credentials),
            seals = RecipientSeals { to -> to.associateWith { PeerKey.NoDrive } },
        ).upload(row(onlyIfUntouched), EventBus())
    }

    private fun row(onlyIfUntouched: Boolean) = Outbox(
        rowId = 1L,
        driveId = driveId,
        uniqueId = Uuid.random(),
        dependencyUniqueId = uniqueId,
        priority = 1000,
        lastAttempt = 0,
        nextRunTime = 0,
        checkOutCount = 0,
        checkOutStamp = null,
        uploadType = DriveOutboxUploader.TagUntouchedFile,
        json = OdinSystemSerializer.serialize(TagUntouchedFileOutboxRequest(driveId, uniqueId, listOf(tag), onlyIfUntouched)).encodeToByteArray(),
        files = null,
    )

    @Test
    fun theTagsAreAddedOnlyAtTheLocalVersionOfDataNeverWrittenAndNothingIsRemoved() = runTest {
        send()

        assertEquals(LocalTagsBatch(addTags = listOf(tag), removeTags = emptyList(), files = listOf(LocalTagsFile(fileId, Uuid.NIL))), batches.single())
    }

    @Test
    fun aFileWhoseLocalDataWasWrittenAlreadyIsLeftAsItIs() = runTest {
        answer = OdinClientErrorCode.VersionTagMismatch

        send()

        assertEquals(1, batches.size, "not tried again over the change")
    }

    @Test
    fun withoutOnlyIfUntouchedTheTagGoesOnWhateverTheLocalDataHolds() = runTest {
        send(onlyIfUntouched = false)

        assertEquals(LocalTagsBatch(addTags = listOf(tag), removeTags = emptyList(), files = listOf(LocalTagsFile(fileId, null))), batches.single())
    }

    @Test
    fun aFileGoneSinceItsHeaderWasReadIsNothingToTag() = runTest {
        answer = OdinClientErrorCode.FileNotFound

        send()

        assertEquals(1, batches.size)
    }

    @Test
    fun aFileNotThereYetIsWaitedForNotDropped() = runTest {
        fileThere = false

        val e = assertFailsWith<Exception> { send() }

        assertNull(classifyPermanentFailure(e), "retried on the Outbox's backoff")
        assertTrue(batches.isEmpty())
    }
}
