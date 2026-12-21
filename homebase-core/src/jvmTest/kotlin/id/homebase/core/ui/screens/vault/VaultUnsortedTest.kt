@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.ui.screens.vault.model.VAULT_FILE_TYPE
import id.homebase.core.ui.screens.vault.model.VaultFileContent
import id.homebase.core.ui.screens.vault.model.VaultSection
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** An entry with no section, or with a section that no longer exists, must still be listed in Vault. */
class VaultUnsortedTest {
    private val vaultDrive = vaultLabeledDrive.drive.alias

    private fun vaultEntryFile(uniqueId: Uuid, groupId: Uuid?) = HomebaseFile(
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
            payloads = listOf(PayloadDescriptor(key = "vlt_pg_00", contentType = "image/jpeg", bytesWritten = 1024L)),
        ),
        serverMetadata = ServerMetadata(),
    )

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
}
