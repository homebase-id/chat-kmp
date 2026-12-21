package id.homebase.core.share

import id.homebase.api.file.FileOperationsProvider
import id.homebase.core.util.deleteQuietly
import id.homebase.core.util.moveOrCopy
import id.homebase.core.vault.VaultFileSaver
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Opens a file the app made in one of its own apps, staged as a share of its own so that app cleans it up as it does any share. */
@OptIn(ExperimentalUuidApi::class)
class InAppShare(
    private val shareContentProcessor: ShareContentProcessor,
    private val shareRouter: ShareRouter,
    private val fileOperationsProvider: FileOperationsProvider,
) : VaultFileSaver {

    override suspend fun openInVault(localPath: String, contentType: String, entryName: String): Boolean =
        open(ShareDestination.Vault, localPath, contentType, entryName)

    /** Takes [localPath] away; false when [destination] can't take the file. */
    suspend fun open(destination: ShareDestination, localPath: String, contentType: String, entryName: String, text: String? = null): Boolean {
        try {
            val fileName = "${Uuid.random()}/$entryName"
            fileOperationsProvider.moveOrCopy(localPath, shareContentProcessor.resolveFilePath(fileName))
            return shareRouter.openStaged(
                SharedContentDescriptor(
                    contentType = if (contentType.startsWith("image/")) SharedContentType.IMAGE else SharedContentType.FILE,
                    text = text,
                    fileNames = listOf(fileName),
                    mimeTypes = listOf(contentType),
                    destination = destination,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally {
            fileOperationsProvider.deleteQuietly(localPath)
        }
    }
}
