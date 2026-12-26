@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.file.CONTENT_TYPE_MARKDOWN
import id.homebase.api.sync.FirstSync
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.note.VaultNoteEditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.ui.screens.vault.model.VAULT_FILE_TYPE
import id.homebase.core.ui.screens.vault.model.VAULT_SECTION_TYPE
import id.homebase.core.ui.screens.vault.model.VaultFileContent
import id.homebase.core.ui.screens.vault.model.VaultSection
import id.homebase.core.ui.screens.vault.model.VaultSectionContent
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class VaultUnsortedTest {
    private val vaultDrive = vaultLabeledDrive.drive.alias

    private fun vaultEntryFile(uniqueId: Uuid, groupId: Uuid?, contentType: String = "image/jpeg") = HomebaseFile(
        fileId = Uuid.random(),
        driveId = vaultDrive,
        serverFileIsEncrypted = true,
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Standard,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16) { 3 })),
        fileMetadata = FileMetadata(
            created = UnixTimeUtc(1_000),
            updated = UnixTimeUtc(1_000),
            isEncrypted = true,
            versionTag = Uuid.random(),
            appData = AppFileMetaData(
                uniqueId = uniqueId,
                fileType = VAULT_FILE_TYPE,
                groupId = groupId,
                content = OdinSystemSerializer.serialize(VaultFileContent(name = "photo.jpg")),
            ),
            payloads = listOf(PayloadDescriptor(key = "vlt_pg_00", contentType = contentType, bytesWritten = 1024L)),
        ),
        serverMetadata = ServerMetadata(),
    )

    private fun vaultSectionFile(uniqueId: Uuid) = vaultEntryFile(uniqueId, groupId = null).let { file ->
        file.copy(
            fileMetadata = file.fileMetadata.copy(
                appData = file.fileMetadata.appData.copy(
                    fileType = VAULT_SECTION_TYPE,
                    content = OdinSystemSerializer.serialize(VaultSectionContent(title = "Passports", sortOrder = 0)),
                ),
                payloads = emptyList(),
            ),
        )
    }

    private suspend fun FeedTestEnv.seed(vararg files: HomebaseFile) =
        MainIndexMetaHelpers.HomebaseFileProcessor(databaseManager).baseUpsertEntryZapZap(
            identityId = credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = vaultDrive,
            fileHeaders = files.toList(),
            cursor = null,
        )

    private fun VaultStream.unsortedIds() = unsortedEntries(sections.value, entriesBySection.value).map { it.uniqueId }

    private fun section(id: Uuid) = VaultSection(sectionId = id, fileId = Uuid.random(), title = "Passports", sortOrder = 0)

    @Test
    fun aSaveWithNoSectionIsListedAfterAColdLoad() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val saved = Uuid.random()
        env.seed(vaultEntryFile(saved, groupId = null))
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))

        stream.loadAll()
        advanceUntilIdle()

        assertEquals(listOf(saved), stream.unsortedIds())
        env.close()
    }

    @Test
    fun aSaveWithNoSectionIsListedWhenItArrivesLive() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))
        advanceUntilIdle()
        val saved = Uuid.random()

        env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(vaultDrive, listOf(vaultEntryFile(saved, groupId = null))))
        runCurrent()

        assertEquals(listOf(saved), stream.unsortedIds())
        env.close()
    }

    @Test
    fun entriesOfAMissingSectionAreUnsortedAndAnExistingSectionKeepsItsOwn() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))
        advanceUntilIdle()
        val kept = Uuid.random()
        val orphan = Uuid.random()
        val sectionId = Uuid.random()
        stream.insertOptimisticSection(section(sectionId))

        env.eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                vaultDrive,
                listOf(vaultEntryFile(kept, groupId = sectionId), vaultEntryFile(orphan, groupId = Uuid.random())),
            )
        )
        runCurrent()

        assertEquals(listOf(orphan), stream.unsortedIds())
        assertEquals(listOf(kept), stream.entriesBySection.value[sectionId]?.map { it.uniqueId })
        env.close()
    }

    @Test
    fun aNoteWithNoSectionOpensInTheEditor() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val env = FeedTestEnv(this)
        env.login()
        val note = Uuid.random()
        env.seed(vaultEntryFile(note, groupId = null, contentType = CONTENT_TYPE_MARKDOWN))
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))
        stream.loadAll()
        advanceUntilIdle()
        val service = VaultService(env.outboxSync, env.optimisticWriter, env.uploadService, backgroundScope)
        val uploader = VaultUploaderService(
            env.uploadService, env.fileOps, PayloadDownloadService(env.payloadReader, env.fileOps),
            LocalAttachmentContextStore(env.eventBus, backgroundScope), service,
        )
        assertEquals(listOf(note), stream.unsortedIds())
        val editor = VaultNoteEditorViewModel(null, note, stream, service, uploader, env.fileOps)

        editor.onDelete()

        assertEquals(emptyList(), stream.unsortedIds())
        editor.viewModelScope.cancel()
        env.close()
        Dispatchers.resetMain()
    }

    @Test
    fun aSectionDeletedBeforeARestartStaysGoneWithItsEntriesUntilTheDeleteSyncs() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val deleteSynced = Uuid.random()
        val stillThere = Uuid.random()
        env.seed(vaultSectionFile(stillThere), vaultEntryFile(Uuid.random(), groupId = deleteSynced), vaultEntryFile(Uuid.random(), groupId = stillThere))
        listOf(deleteSynced, stillThere).forEach {
            env.outboxSync.tryEnqueue(DeleteFilesByGroupIdOutboxRequest(driveId = vaultDrive, groupIds = listOf(it)), sendNow = false)
        }
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))

        stream.loadAll()
        advanceUntilIdle()

        assertEquals(emptyList(), stream.sections.value)
        assertEquals(emptyList(), stream.unsortedIds())
        env.close()
    }

    @Test
    fun anUnreadableQueuedDeleteDoesNotEmptyTheVault() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val saved = Uuid.random()
        env.seed(vaultEntryFile(saved, groupId = null))
        env.databaseManager.outbox.insert(vaultDrive, Uuid.random(), null, 100, DriveOutboxUploader.DeleteFilesByGroupId, "{}".encodeToByteArray(), null)
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))

        stream.loadAll()
        advanceUntilIdle()

        assertEquals(listOf(saved), stream.unsortedIds())
        env.close()
    }

    @Test
    fun anEntryThatMovesIsListedOnceUnderItsNewSection() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))
        advanceUntilIdle()
        val moved = Uuid.random()
        env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(vaultDrive, listOf(vaultEntryFile(moved, groupId = null))))
        runCurrent()
        assertEquals(listOf(moved), stream.unsortedIds())

        env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(vaultDrive, listOf(vaultEntryFile(moved, groupId = Uuid.random()))))
        runCurrent()

        assertEquals(listOf(moved), stream.unsortedIds())
        env.close()
    }

    @Test
    fun anEntryOfASectionWhoseDeleteIsQueuedStaysHiddenWhenItArrivesLive() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val deleted = Uuid.random()
        env.outboxSync.tryEnqueue(DeleteFilesByGroupIdOutboxRequest(driveId = vaultDrive, groupIds = listOf(deleted)), sendNow = false)
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope, MutableStateFlow(FirstSync.Ended))
        stream.loadAll()
        advanceUntilIdle()

        env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(vaultDrive, listOf(vaultSectionFile(deleted), vaultEntryFile(Uuid.random(), groupId = deleted))))
        runCurrent()

        assertEquals(emptyList(), stream.sections.value)
        assertEquals(emptyList(), stream.unsortedIds())
        env.close()
    }
}
