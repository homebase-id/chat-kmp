package id.homebase.api.client.drives.files

import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.drives.upload.contentChangeOf
import id.homebase.api.client.drives.GlobalTransitIdFileIdentifier
import id.homebase.api.client.drives.upload.UpdateFileOverPeerRequest
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.upload.CreateFileResult
import id.homebase.api.client.drives.upload.RemoteGlobalTransitIdFileIdentifier
import id.homebase.api.client.drives.upload.TransferUploadStatus
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.TransitUploadResult
import id.homebase.api.client.peer.PeerDriveUploadProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateFileResult
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.InputProvider
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// Feed comments live in the Comment file system, which sync never reads: the outbox is the only place the
// local copy can learn its server identity, and every write to it must name the Comment file system.
class DriveOutboxUploaderCommentFileTest {

    private val driveId = Uuid.parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val uniqueId = Uuid.parse("dddddddd-dddd-dddd-dddd-dddddddddddd")
    private val optimisticFileId = Uuid.parse("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val serverFileId = Uuid.parse("cccccccc-cccc-cccc-cccc-cccccccccccc")
    private val serverVersionTag = Uuid.parse("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee")
    private val serverGtid = Uuid.parse("ffffffff-ffff-ffff-ffff-ffffffffffff")

    private val requests = mutableListOf<Pair<HttpMethod, Url>>()
    private val bodies = mutableListOf<String>()

    private val mockEngine = MockEngine { request ->
        requests.add(request.method to request.url)
        // The peer delete route takes plain JSON; every other one here the shared-secret envelope.
        (request.body as? TextContent)?.let {
            bodies += if (request.url.encodedPath.endsWith("/senddeleterequest")) it.text else CryptoHelper.decryptContentAsString(it.text, ByteArray(16))
        }
        val body = when {
            request.url.encodedPath.endsWith("/senddeleterequest") -> """{"author.example.com":"enqueued"}"""
            request.url.encodedPath.endsWith("/query-batch") -> authorsCopyBatch
            request.url.encodedPath.endsWith("/send-status") -> """{"pending":$ourSendPending}"""
            request.url.encodedPath.contains("/peer/") && request.method == HttpMethod.Patch ->
                OdinSystemSerializer.serialize(
                    UpdateFileResult(
                        fileId = serverFileId,
                        driveId = peerDrive.alias,
                        newVersionTag = Uuid.random(),
                        recipientStatus = mapOf("author.example.com" to peerEditStatus),
                    )
                )
            request.url.encodedPath.contains("/peer/") ->
                OdinSystemSerializer.serialize(
                    TransitUploadResult(
                        recipientStatus = mapOf("author.example.com" to TransferUploadStatus.Enqueued),
                        remoteGlobalTransitIdFileIdentifier = RemoteGlobalTransitIdFileIdentifier(serverGtid, peerDrive),
                    )
                )
            request.method == HttpMethod.Patch -> OdinSystemSerializer.serialize(
                UpdateFileResult(fileId = serverFileId, driveId = driveId, newVersionTag = Uuid.random())
            )
            request.url.encodedPath.contains("delete-batch") ->
                OdinSystemSerializer.serialize(DeleteFileIdBatchResult(results = emptyList()))
            else -> OdinSystemSerializer.serialize(
                CreateFileResult(
                    fileId = serverFileId,
                    driveId = driveId,
                    globalTransitId = serverGtid,
                    newVersionTag = serverVersionTag,
                )
            )
        }
        respond(body, HttpStatusCode.OK)
    }

    private val peerDrive = TargetDrive(alias = Uuid.random(), type = Uuid.random())

    private var authorsCopyBatch = batchOf(authorsCopyJson())
    private var peerEditStatus = TransferUploadStatus.Enqueued
    private var ourSendPending = false

    private fun batchOf(vararg files: String) =
        """{"invalidDrive":false,"queryTime":0,"includeMetadataHeader":true,"hasMoreRows":false,"searchResults":[${files.joinToString(",")}]}"""

    private fun authorsCopyJson(fileState: String = "active") = """
        {
          "fileId": "$serverFileId", "driveId": "${peerDrive.alias}", "fileState": "$fileState", "fileSystemType": "comment",
          "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "iv": "AAAA", "encryptedAesKey": "AAAA" },
          "fileMetadata": {
            "globalTransitId": "$serverGtid", "versionTag": "$serverVersionTag", "created": 1, "updated": 1, "isEncrypted": false,
            "appData": { "uniqueId": "$uniqueId", "groupId": "${Uuid.random()}", "fileType": 801, "userDate": 5, "content": "{}" }
          },
          "serverMetadata": {}
        }
    """.trimIndent()

    private val httpClient = HttpClient(mockEngine)
    private val credentialsManager = CredentialsManager()
    private var tempDir: String = ""
    private lateinit var dbm: DatabaseManager

    private val fileOps = object : FileOperationsProvider {
        override fun getCacheDirectory() = tempDir
        override fun openFileInput(path: String): InputProvider = error("not used")
        override suspend fun readFileBytes(path: String): ByteArray = error("not used")
        override fun deleteTempFile(path: String) = false
        override fun getFileSize(path: String) = 0L
        override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String = error("not used")
        override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
        override suspend fun writeStream(path: String, data: Flow<ByteArray>) = error("not used")
    }

    @BeforeTest
    fun setup() = runBlocking {
        tempDir = Files.createTempDirectory("hb-uploader-comment-test").toString()
        credentialsManager.setActiveCredentials(
            ApiCredentials.create(
                domain = OdinId("owner.test"),
                clientAccessToken = "test-token",
                sharedSecret = SecureByteArray(ByteArray(16)),
            )
        )
        dbm = DatabaseManager({ createInMemoryDatabase() })
    }

    @AfterTest
    fun tearDown() {
        dbm.close()
        httpClient.close()
        runCatching {
            Files.walk(java.nio.file.Path.of(tempDir))
                .sorted(Comparator.reverseOrder())
                .forEach { Files.deleteIfExists(it) }
        }
    }

    private fun uploader() = DriveOutboxUploader(
        driveUploadProvider = DriveUploadProvider(httpClient, credentialsManager, fileOps),
        fileProvider = DriveFileProvider(
            httpClient, credentialsManager, DriveFileProviderCached(httpClient, credentialsManager, fileOps),
        ),
        operationsProvider = DriveFileOperationsProvider(httpClient, credentialsManager),
        reactionProvider = DriveFileGroupReactionProvider(httpClient, credentialsManager),
        databaseManager = dbm,
        credentialsManager = credentialsManager,
        peerUploadProvider = PeerDriveUploadProvider(httpClient, credentialsManager, fileOps),
        fileHttpProvider = DriveFileHttpProvider(httpClient, credentialsManager),
        seals = RecipientSeals { to -> to.associateWith { PeerKey.NoDrive } },
    )

    private suspend fun identityId() = credentialsManager.requireActiveCredentials().getIdentityId()

    private suspend fun insertOptimisticRow() {
        val file = HomebaseFile(
            fileId = optimisticFileId,
            driveId = driveId,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader.newRandom16(),
            fileMetadata = FileMetadata(appData = AppFileMetaData(uniqueId = uniqueId, fileType = 801)),
            serverMetadata = ServerMetadata(),
        )
        val record = MainIndexMetaHelpers.HomebaseFileProcessor(dbm)
            .convertFileHeaderToDriveMainIndexRecord(identityId(), driveId, file)
        MainIndexMetaHelpers.upsertDriveMainIndex(dbm, record)
    }

    private fun outbox(uploadType: Long, request: Any): Outbox = Outbox(
        rowId = 1L,
        driveId = driveId,
        uniqueId = uniqueId,
        dependencyUniqueId = null,
        priority = 0L,
        lastAttempt = 0L,
        nextRunTime = 0L,
        checkOutCount = 0L,
        checkOutStamp = 1L,
        uploadType = uploadType,
        json = when (request) {
            is UploadFileRequest -> OdinSystemSerializer.serialize(request)
            is UpdateFileByUniqueIdRequest -> OdinSystemSerializer.serialize(request)
            is DeleteLocalFilesByFileIdRequest -> OdinSystemSerializer.serialize(request)
            is UpdateFileOverPeerRequest -> OdinSystemSerializer.serialize(request)
            is DeleteFileOverPeerRequest -> OdinSystemSerializer.serialize(request)
            else -> error("unsupported")
        }.encodeToByteArray(),
        files = null,
    )

    private fun create(fileSystemType: FileSystemType?) = outbox(
        DriveOutboxUploader.UploadNewFile,
        UploadFileRequest(
            driveId = driveId,
            keyHeader = KeyHeader.empty(),
            metadata = UploadFileMetadata(
                allowDistribution = false,
                isEncrypted = false,
                appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = 801, content = "{}"),
            ),
            fileSystemType = fileSystemType,
        ),
    )

    @Test
    fun `a Comment file create gives the local row the server's fileId, versionTag and globalTransitId`() = runTest {
        insertOptimisticRow()

        uploader().upload(create(FileSystemType.Comment), EventBus())

        val local = dbm.driveMainIndex.selectHomebaseFileByUnique(identityId(), driveId, uniqueId)
        assertEquals(serverFileId, local?.fileId)
        assertEquals(serverVersionTag, local?.fileMetadata?.versionTag)
        assertEquals(serverGtid, local?.fileMetadata?.globalTransitId)
    }

    @Test
    fun `a Standard file create leaves the local row for sync to replace`() = runTest {
        insertOptimisticRow()

        uploader().upload(create(fileSystemType = null), EventBus())

        val local = dbm.driveMainIndex.selectHomebaseFileByUnique(identityId(), driveId, uniqueId)
        assertEquals(optimisticFileId, local?.fileId)
        assertNull(local?.fileMetadata?.versionTag)
    }

    @Test
    fun `an update and a delete of a Comment file name the Comment file system`() = runTest {
        val update = UpdateFileByUniqueIdRequest(
            driveId = driveId,
            uniqueId = uniqueId,
            keyHeader = KeyHeader.empty(),
            instructions = FileUpdateInstructionSet(
                transferIv = ByteArray(16),
                locale = UpdateLocale.Local,
                recipients = emptyList(),
                manifest = UpdateManifest.build(payloads = null, toDeletePayloads = null, thumbnails = null, generatePayloadIv = false),
            ),
            metadata = UploadFileMetadata(
                allowDistribution = false,
                isEncrypted = false,
                versionTag = serverVersionTag,
                appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = 801, content = "{}"),
            ),
            fileSystemType = FileSystemType.Comment,
        )
        val delete = DeleteLocalFilesByFileIdRequest(
            driveId = driveId,
            fileIds = listOf(serverFileId),
            fileSystemType = FileSystemType.Comment,
        )

        uploader().upload(outbox(DriveOutboxUploader.UpdateFile, update), EventBus())
        uploader().upload(outbox(DriveOutboxUploader.DeleteFile, delete), EventBus())

        assertEquals(listOf("Comment", "Comment"), requests.map { it.second.parameters["xfst"] })
    }

    @Test
    fun `an over-peer Comment create is sent to the author's drive and writes nothing to our own`() = runTest {
        insertOptimisticRow()
        val author = OdinId("author.example.com")
        val request = UploadFileRequest(
            driveId = driveId,
            keyHeader = KeyHeader.empty(),
            metadata = UploadFileMetadata(
                allowDistribution = true,
                isEncrypted = false,
                appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = 801, content = "{}"),
            ),
            transitOptions = TransitOptions(recipients = listOf(author), remoteTargetDrive = peerDrive),
            fileSystemType = FileSystemType.Comment,
        )

        uploader().upload(outbox(DriveOutboxUploader.UploadNewFileOverPeer, request), EventBus())

        val sent = requests.single()
        assertEquals("/peer/author.example.com/drives/${peerDrive.alias}/files/send", sent.second.encodedPath.substringAfter("/v2"))
        assertEquals("Comment", sent.second.parameters["xfst"])
        val local = dbm.driveMainIndex.selectHomebaseFileByUnique(identityId(), driveId, uniqueId)
        assertEquals(optimisticFileId, local?.fileId, "the placeholder row is not adopted as a server file")
        assertNull(local?.fileMetadata?.versionTag)
        // The original's gtid is the only way a reaction can name it until the thread is read again over peer.
        assertEquals(serverGtid, local?.fileMetadata?.globalTransitId)
    }

    @Test
    fun `an edit and a delete of a comment on someone else's post go to the author's drive by its globalTransitId`() = runTest {
        val author = OdinId("author.example.com")
        val delete = DeleteFileOverPeerRequest(
            driveId = driveId,
            uniqueId = uniqueId,
            owner = author,
            file = GlobalTransitIdFileIdentifier(serverGtid, peerDrive),
            fileSystemType = FileSystemType.Comment,
        )

        uploader().upload(outbox(DriveOutboxUploader.UpdateFileOverPeer, peerEdit(author)), EventBus())
        uploader().upload(outbox(DriveOutboxUploader.DeleteFileOverPeer, delete), EventBus())

        val (status, read, edit) = requests
        val (deleteStatus, deleteRead, remove) = requests.drop(3)
        assertEquals("/peer/author.example.com/drives/${peerDrive.alias}/files/by-gtid/$serverGtid/send-status", status.second.encodedPath.substringAfter("/v2"))
        assertEquals(status.second.encodedPath, deleteStatus.second.encodedPath, "the delete waits for our sends too")
        assertEquals(read.second.encodedPath, deleteRead.second.encodedPath, "the delete reads the version it names")
        assertEquals("/peer/author.example.com/drives/${peerDrive.alias}/query-batch", read.second.encodedPath.substringAfter("/v2"))
        assertEquals(HttpMethod.Patch, edit.first)
        assertEquals("/peer/author.example.com/drives/${peerDrive.alias}/files/by-gtid/$serverGtid", edit.second.encodedPath.substringAfter("/v2"))
        assertEquals("Comment", edit.second.parameters["xfst"])
        assertEquals("/peer/author.example.com/drives/${peerDrive.alias}/files/senddeleterequest", remove.second.encodedPath.substringAfter("/v2"))
        val sent = Json.parseToJsonElement(bodies.last()).jsonObject
        assertEquals(listOf("author.example.com"), sent.getValue("recipients").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(serverVersionTag.toString(), sent.getValue("expectedVersionTag").jsonPrimitive.content)
        assertEquals("comment", sent.getValue("fileSystemType").jsonPrimitive.content)
        assertEquals(serverGtid.toString(), sent.getValue("globalTransitIdFileIdentifier").jsonObject.getValue("globalTransitId").jsonPrimitive.content)
    }

    private fun peerEdit(author: OdinId) = UpdateFileOverPeerRequest(
        driveId = driveId,
        uniqueId = uniqueId,
        owner = author,
        remoteDriveId = peerDrive.alias,
        globalTransitId = serverGtid,
        content = "{\"body\":\"edited\"}",
        fileSystemType = FileSystemType.Comment,
    )

    private fun peerDelete() = DeleteFileOverPeerRequest(
        driveId = driveId,
        uniqueId = uniqueId,
        owner = OdinId("author.example.com"),
        file = GlobalTransitIdFileIdentifier(serverGtid, peerDrive),
        fileSystemType = FileSystemType.Comment,
    )

    @Test
    fun `an edit or a delete waits while a send of ours to the owner is still queued on our server`() = runTest {
        ourSendPending = true

        assertFailsWith<IllegalStateException> {
            uploader().upload(outbox(DriveOutboxUploader.UpdateFileOverPeer, peerEdit(OdinId("author.example.com"))), EventBus())
        }
        assertFailsWith<IllegalStateException> { uploader().upload(outbox(DriveOutboxUploader.DeleteFileOverPeer, peerDelete()), EventBus()) }

        assertTrue(requests.all { it.second.encodedPath.endsWith("/send-status") }, "nothing read or sent before then")
    }

    @Test
    fun `an edit of a file deleted on its owner's server, or never landed, is dropped`() = runTest {
        for (copies in listOf(batchOf(authorsCopyJson(fileState = "deleted")), batchOf())) {
            authorsCopyBatch = copies
            assertFailsWith<NotFoundException> {
                uploader().upload(outbox(DriveOutboxUploader.UpdateFileOverPeer, peerEdit(OdinId("author.example.com"))), EventBus())
            }
        }
        assertTrue(requests.none { it.first == HttpMethod.Patch })
    }

    @Test
    fun `a delete of a file deleted on its owner's server, or never landed, is done, nothing sent`() = runTest {
        for (copies in listOf(batchOf(authorsCopyJson(fileState = "deleted")), batchOf())) {
            authorsCopyBatch = copies
            uploader().upload(outbox(DriveOutboxUploader.DeleteFileOverPeer, peerDelete()), EventBus())
        }
        assertTrue(requests.none { it.second.encodedPath.endsWith("/senddeleterequest") })
    }

    @Test
    fun `an edit the sender's server couldn't queue for the owner is retried`() = runTest {
        peerEditStatus = TransferUploadStatus.EnqueuedFailed

        assertFailsWith<IllegalStateException> {
            uploader().upload(outbox(DriveOutboxUploader.UpdateFileOverPeer, peerEdit(OdinId("author.example.com"))), EventBus())
        }
    }

    @Test
    fun `a content change repeats the owner's header as it stands, naming its version`() = runTest {
        val copy = HomebaseFile(
            fileId = serverFileId,
            driveId = peerDrive.alias,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Comment,
            keyHeader = KeyHeader.empty(),
            fileMetadata = FileMetadata(
                globalTransitId = serverGtid,
                versionTag = serverVersionTag,
                appData = AppFileMetaData(uniqueId = uniqueId, groupId = Uuid.random(), fileType = 801, userDate = 5, content = "{}"),
            ),
            serverMetadata = ServerMetadata(),
        )

        val change = contentChangeOf(copy, "{\"body\":\"edited\"}", FileSystemType.Comment)

        assertEquals(serverVersionTag, change.versionTag)
        assertEquals(uniqueId, change.appData.uniqueId)
        assertEquals(801, change.appData.fileType)
        assertEquals(5L, change.appData.userDate)
        assertEquals("{\"body\":\"edited\"}", change.appData.content)
        assertNull(change.appData.groupId, "the Comment writer refuses a groupId")
        assertTrue(change.allowDistribution)
    }
}
