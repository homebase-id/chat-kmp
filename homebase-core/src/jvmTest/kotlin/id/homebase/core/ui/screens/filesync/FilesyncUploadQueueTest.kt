package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.TestTempDirs
import id.homebase.core.filesync.FilesyncProtocol
import io.github.vinceglb.filekit.PlatformFile
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** Uploads against a drive held in memory: nothing goes into a folder the tree doesn't show. */
class FilesyncUploadQueueTest {

    private class Folder(val nodeId: Uuid, val parent: Uuid, var removed: Boolean = false) {
        val fileId: Uuid = Uuid.random()
        val key: KeyHeader = KeyHeader.newRandom16()
    }

    private val secret = ByteArray(16) { 5 }
    private val folders = mutableListOf<Folder>()
    private val sent = mutableListOf<UploadFileRequest>()
    private var uploadGate: CompletableDeferred<Unit>? = null
    // One upload goes up per element sent, so the queue can be kept busy.
    private var uploadTurns: Channel<Unit>? = null
    // Left out of the next query, as the server leaves out what changed in its last second.
    private val hiddenOnce = mutableSetOf<Uuid>()
    private val dir = TestTempDirs.dir("filesync-queue").toString()

    private val queue = run {
        val credentials = CredentialsManager()
        runBlocking { credentials.setActiveCredentials(ApiCredentials.create(OdinId("pippin.dotyou.cloud"), "token", SecureByteArray(secret.copyOf()))) }
        val http = HttpClient(MockEngine { request ->
            val params = OdinSystemSerializer.deserialize<QueryBatchRequest>(CryptoHelper.decryptContentAsString(request.body.toByteArray().decodeToString(), secret)).queryParams
            val found = folders.filter { folder ->
                (params.archivalStatus == null || (if (folder.removed) 2 else 0) in params.archivalStatus!!) &&
                    (params.groupId == null || folder.parent in params.groupId!!) &&
                    (params.clientUniqueIdAtLeastOne == null || folder.nodeId in params.clientUniqueIdAtLeastOne!!) &&
                    !hiddenOnce.remove(folder.nodeId)
            }
            respond(
                """{"searchResults":[${found.joinToString(",") { serverFile(it) }}],"hasMoreRows":false,"queryTime":1}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val fileOps = OkioFileOperationsProvider(FileSystem.SYSTEM, dir)
        FilesyncUploadQueue(
            testFilesyncRepository(http, credentials),
            FilesyncUploader({ request, _ -> uploadGate?.await(); uploadTurns?.receive(); sent += request }, fileOps, kotlin.time.Clock.System),
            fileOps,
            EventBus(replay = 0),
            inheritShares = { _, _, _ -> false },
            memberWrites = FilesyncMemberWrites({ _, _, _, _ -> error("not used") }, { error("not used") }, { _, _ -> error("not used") }, { _, _, _, _, _, _ -> error("not used") }, fileOps, kotlin.time.Clock.System),
            peerSends = FilesyncPeerSends(EventBus(replay = 0), versionsOn = { _, _ -> emptyMap() }, stillPending = { false }, forgetDriveKey = {}),
        )
    }

    private fun serverFile(folder: Folder): String = runBlocking {
        OdinSystemSerializer.serialize(
            ServerFile(
                fileId = folder.fileId,
                driveId = FilesyncProtocol.DriveAlias,
                fileState = FileState.Active,
                fileSystemType = FileSystemType.Standard,
                sharedSecretEncryptedKeyHeader = EncryptedKeyHeader.encryptKeyHeaderAes(folder.key, ByteArray(16) { 9 }, SecureByteArray(secret)),
                fileMetadata = FileMetadata(
                    updated = UnixTimeUtc(1),
                    versionUpdated = UnixTimeUtc(1),
                    isEncrypted = true,
                    versionTag = Uuid.random(),
                    appData = AppFileMetaData(
                        uniqueId = folder.nodeId,
                        groupId = folder.parent,
                        fileType = FilesyncProtocol.FolderFileType,
                        archivalStatus = ArchivalStatus(if (folder.removed) 2 else 0),
                        content = Base64.encode(folder.key.encryptDataAes("""{"v":1,"name":"F${folder.nodeId.toString().take(4)}"}""".encodeToByteArray())),
                    ),
                ),
                serverMetadata = ServerMetadata(),
            )
        )
    }

    private fun folder(parent: Uuid = FilesyncProtocol.RootNodeId) = Folder(Uuid.random(), parent).also { folders += it }

    private fun file(name: String = "notes.txt") = PlatformFile(File(dir, name).apply { writeText("hello") })

    private fun CoroutineScope.firstError() = async(start = CoroutineStart.UNDISPATCHED) { queue.errors.first().error }

    @Test
    fun aFileForARemovedFolderIsRefusedAndTheUserToldWhy() = runBlocking {
        val gone = folder().apply { removed = true }
        val error = firstError()

        assertEquals(0, queue.add(gone.nodeId, listOf(file())).await())

        assertEquals(FilesyncError.FolderDeleted, withTimeout(5_000) { error.await() })
        assertTrue(queue.uploads.value.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aLiveFolderInsideARemovedOneIsRefusedToo() = runBlocking {
        val inside = folder(parent = folder().apply { removed = true }.nodeId)
        val error = firstError()

        assertEquals(0, queue.add(inside.nodeId, listOf(file())).await())

        assertEquals(FilesyncError.FolderDeleted, withTimeout(5_000) { error.await() })
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aFolderRemovedWhileTheFileWaitsGetsNoUploadAndTheRowFails() = runBlocking {
        val target = folder(parent = folder().nodeId)
        uploadGate = CompletableDeferred()
        assertEquals(1, queue.add(FilesyncProtocol.RootNodeId, listOf(file("first.txt"))).await())
        assertEquals(1, queue.add(target.nodeId, listOf(file("second.txt"))).await())
        val error = firstError()

        folders.single { it.nodeId == target.parent }.removed = true
        uploadGate!!.complete(Unit)

        assertEquals(FilesyncError.FolderDeleted, withTimeout(5_000) { error.await() })
        val failed = withTimeout(5_000) { queue.uploads.first { list -> list.any { it.failed } } }.single()
        assertEquals(target.nodeId, failed.parentId)
        assertEquals(listOf(FilesyncProtocol.RootNodeId), sent.map { it.metadata.appData.groupId })
    }

    @Test
    fun aFolderDeletedAfterAnUploadIntoItTakesNoMore() = runBlocking {
        val target = folder()
        uploadGate = CompletableDeferred()
        assertEquals(1, queue.add(target.nodeId, listOf(file("first.txt"))).await())
        withTimeout(5_000) { queue.uploads.first { list -> list.any { it.name != null } } }
        assertEquals(2, queue.add(target.nodeId, listOf(file("second.txt"), file("third.txt"))).await())
        val error = firstError()

        target.removed = true
        uploadGate!!.complete(Unit)

        assertEquals(FilesyncError.FolderDeleted, withTimeout(5_000) { error.await() })
        withTimeout(5_000) { queue.uploads.first { list -> list.size == 2 && list.all { it.failed } } }
        assertEquals(1, sent.size, "only the file checked before the delete went up")
    }

    @Test
    fun aFolderRestoredWhileTheQueueIsStillBusyTakesNewFiles() = runBlocking {
        val restored = folder()
        val other = folder()
        val turns = Channel<Unit>(Channel.UNLIMITED).also { uploadTurns = it }
        assertEquals(1, queue.add(other.nodeId, listOf(file("first.txt"))).await())
        assertEquals(1, queue.add(restored.nodeId, listOf(file("second.txt"))).await())
        assertEquals(1, queue.add(other.nodeId, listOf(file("third.txt"))).await())
        val error = firstError()

        restored.removed = true
        turns.send(Unit)
        assertEquals(FilesyncError.FolderDeleted, withTimeout(5_000) { error.await() })
        restored.removed = false
        assertEquals(1, queue.add(restored.nodeId, listOf(file("fourth.txt"))).await())
        repeat(2) { turns.send(Unit) }

        withTimeout(5_000) { queue.uploads.first { list -> list.size == 1 && list.single().failed } }
        assertEquals(listOf(other.nodeId, other.nodeId, restored.nodeId), sent.map { it.metadata.appData.groupId })
    }

    @Test
    fun aFolderJustWrittenThatTheFirstQueryLeavesOutStillTakesTheFile() = runBlocking {
        val target = folder(parent = folder().nodeId)
        hiddenOnce += target.nodeId

        assertEquals(1, queue.add(target.nodeId, listOf(file())).await())

        withTimeout(5_000) { queue.uploads.first { it.isEmpty() } }
        assertEquals(listOf(target.nodeId), sent.map { it.metadata.appData.groupId })
    }

    @Test
    fun aFolderGoneForGoodRefusesTheFile() = runBlocking {
        val error = firstError()

        assertEquals(0, queue.add(Uuid.random(), listOf(file())).await())

        assertEquals(FilesyncError.FolderDeleted, withTimeout(5_000) { error.await() })
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aFileForALiveFolderUploadsIntoIt() = runBlocking {
        val target = folder(parent = folder().nodeId)

        assertEquals(1, queue.add(target.nodeId, listOf(file())).await())

        withTimeout(5_000) { queue.uploads.first { it.isEmpty() } }
        assertEquals(listOf(target.nodeId), sent.map { it.metadata.appData.groupId })
    }
}
