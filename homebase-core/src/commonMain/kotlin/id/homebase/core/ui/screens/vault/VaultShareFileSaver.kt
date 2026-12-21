package id.homebase.core.ui.screens.vault

import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.systemFileSystem
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.ShareRouter
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.share.SharedContentType
import id.homebase.core.vault.VaultFileSaver
import okio.Path.Companion.toPath
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
class VaultShareFileSaver(
    private val shareContentProcessor: ShareContentProcessor,
    private val shareRouter: ShareRouter,
    private val fileOperationsProvider: FileOperationsProvider,
) : VaultFileSaver {

    override suspend fun openInVault(localPath: String, contentType: String, entryName: String): Boolean {
        try {
            // Staged as a share of its own, so Vault cleans it up as it does any share once the add ends.
            val fileName = "${Uuid.random()}/$entryName"
            val target = shareContentProcessor.resolveFilePath(fileName).toPath()
            systemFileSystem.createDirectories(target.parent!!)
            systemFileSystem.copy(localPath.toPath(), target)
            shareRouter.openVault(
                SharedContentDescriptor(
                    contentType = SharedContentType.FILE,
                    fileNames = listOf(fileName),
                    mimeTypes = listOf(contentType),
                    destination = ShareDestination.Vault,
                )
            )
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally {
            try { fileOperationsProvider.deleteTempFile(localPath) } catch (_: Exception) { }
        }
    }
}
