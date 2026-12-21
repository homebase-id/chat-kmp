@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.file.CONTENT_TYPE_MARKDOWN
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.note.VaultNoteEditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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

    private fun section(id: Uuid) = VaultSection(sectionId = id, fileId = Uuid.random(), title = "Passports", sortOrder = 0)

    @Test
    fun aSaveWithNoSectionIsListedAfterAColdLoad() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val saved = Uuid.random()
        MainIndexMetaHelpers.HomebaseFileProcessor(env.databaseManager).baseUpsertEntryZapZap(
            identityId = env.credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = vaultDrive,
            fileHeaders = listOf(vaultEntryFile(saved, groupId = null)),
            cursor = null,
        )
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope)

        stream.loadAll()
        advanceUntilIdle()

        assertEquals(listOf(saved), unsortedEntries(stream.sections.value, stream.entriesBySection.value).map { it.uniqueId })
        env.close()
    }

    @Test
    fun aSaveWithNoSectionIsListedWhenItArrivesLive() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope)
        advanceUntilIdle()
        val saved = Uuid.random()

        env.eventBus.emit(BackendEvent.DataEvent.BatchReceived(vaultDrive, listOf(vaultEntryFile(saved, groupId = null))))
        runCurrent()

        assertEquals(listOf(saved), unsortedEntries(stream.sections.value, stream.entriesBySection.value).map { it.uniqueId })
        env.close()
    }

    @Test
    fun entriesOfAMissingSectionAreUnsortedAndAnExistingSectionKeepsItsOwn() = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope)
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

        assertEquals(listOf(orphan), unsortedEntries(stream.sections.value, stream.entriesBySection.value).map { it.uniqueId })
        assertEquals(listOf(kept), stream.entriesBySection.value[sectionId]?.map { it.uniqueId })
        env.close()
    }

    @Test
    fun aNoteWithNoSectionOpensInTheEditor() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val env = FeedTestEnv(this)
        env.login()
        val note = Uuid.random()
        MainIndexMetaHelpers.HomebaseFileProcessor(env.databaseManager).baseUpsertEntryZapZap(
            identityId = env.credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = vaultDrive,
            fileHeaders = listOf(vaultEntryFile(note, groupId = null, contentType = CONTENT_TYPE_MARKDOWN)),
            cursor = null,
        )
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope)
        stream.loadAll()
        advanceUntilIdle()
        val service = VaultService(env.outboxSync, env.optimisticWriter, env.uploadService, backgroundScope)
        val uploader = VaultUploaderService(
            env.uploadService, env.fileOps, PayloadDownloadService(env.payloadReader, env.fileOps),
            LocalAttachmentContextStore(env.eventBus, backgroundScope), service,
        )
        assertEquals(listOf(note), unsortedEntries(stream.sections.value, stream.entriesBySection.value).map { it.uniqueId })
        val editor = VaultNoteEditorViewModel(null, note, stream, service, uploader, env.fileOps)

        // Delete acts only on the note the editor found.
        editor.onDelete()

        assertEquals(emptyList(), unsortedEntries(stream.sections.value, stream.entriesBySection.value))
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
        MainIndexMetaHelpers.HomebaseFileProcessor(env.databaseManager).baseUpsertEntryZapZap(
            identityId = env.credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = vaultDrive,
            fileHeaders = listOf(
                vaultSectionFile(stillThere),
                vaultEntryFile(Uuid.random(), groupId = deleteSynced),
                vaultEntryFile(Uuid.random(), groupId = stillThere),
            ),
            cursor = null,
        )
        listOf(deleteSynced, stillThere).forEach {
            env.outboxSync.tryEnqueue(DeleteFilesByGroupIdOutboxRequest(driveId = vaultDrive, groupIds = listOf(it)), sendNow = false)
        }
        val stream = VaultStream(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope)

        stream.loadAll()
        advanceUntilIdle()

        assertEquals(emptyList(), stream.sections.value)
        assertEquals(emptyList(), unsortedEntries(stream.sections.value, stream.entriesBySection.value))
        env.close()
    }
}
