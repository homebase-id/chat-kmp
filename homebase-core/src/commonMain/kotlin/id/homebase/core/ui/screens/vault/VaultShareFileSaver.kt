package id.homebase.core.ui.screens.vault

import id.homebase.api.file.FileOperationsProvider
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.ShareRouter
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.share.SharedContentType
import id.homebase.core.util.deleteQuietly
import id.homebase.core.vault.VaultFileSaver
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
class VaultShareFileSaver(
    private val shareContentProcessor: ShareContentProcessor,
    private val shareRouter: ShareRouter,
    private val vaultShareFlowState: VaultShareFlowState,
    private val fileOperationsProvider: FileOperationsProvider,
) : VaultFileSaver {

    override suspend fun openInVault(localPath: String, contentType: String, entryName: String): Boolean {
        try {
            // Staged as a share of its own, so Vault cleans it up as it does any share once the add ends.
            val fileName = "${Uuid.random()}/$entryName"
            val target = shareContentProcessor.resolveFilePath(fileName)
            if (!fileOperationsProvider.moveFile(localPath, target)) {
                fileOperationsProvider.writeStream(target, fileOperationsProvider.readFileAsFlow(localPath, COPY_CHUNK))
            }
            // A share from another app still waiting on Vault joins this one instead of being replaced.
            val waiting = vaultShareFlowState.consume()?.share
            shareRouter.openVault(
                SharedContentDescriptor(
                    contentType = SharedContentType.FILE,
                    fileNames = waiting?.fileNames.orEmpty() + fileName,
                    mimeTypes = waiting?.mimeTypes.orEmpty() + contentType,
                    destination = ShareDestination.Vault,
                )
            )
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally {
            fileOperationsProvider.deleteQuietly(localPath)
        }
    }
}

private const val COPY_CHUNK = 256 * 1024
