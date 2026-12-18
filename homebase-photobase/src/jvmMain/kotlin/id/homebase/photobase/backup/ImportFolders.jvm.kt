package id.homebase.photobase.backup

import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

actual fun importFolders(): ImportFolders? = DiskImportFolders

internal object DiskImportFolders : ImportFolders {
    override fun pathOf(folder: PlatformFile): String = folder.file.absolutePath

    override fun doneFolderOf(root: String): String {
        val path = File(root).absoluteFile.toPath().normalize()
        val name = path.fileName?.toString()
        return if (path.parent == null || name.isNullOrEmpty() || path.isMountPoint()) {
            path.resolve(ROOT_DONE_FOLDER).toString()
        } else {
            path.resolveSibling("$name$DONE_SUFFIX").toString()
        }
    }

    override suspend fun list(root: String): ImportListing? = withContext(Dispatchers.IO) {
        if (!File(root).isDirectory) return@withContext null
        val start = File(root).toPath().toRealPath()
        val done = Path.of(doneFolderOf(start.toString()))
        val listed = readDropped(listOf(start.toFile()), leaveOut = done)
        ImportListing(
            done = done.toString(),
            files = listed.files.sortedBy { it.path }.map { ImportFile(it, done.resolve(start.relativize(Path.of(it.path))).toString()) },
            unreadable = listed.unreadable,
        )
    }

    // A card or drive's root, such as /Volumes/NO NAME: beside it is another volume, where a move can't go.
    private fun Path.isMountPoint(): Boolean =
        runCatching { Files.getFileStore(this) != Files.getFileStore(parent) }.getOrDefault(false)

    private const val DONE_SUFFIX = " (in Homebase)"
    private const val ROOT_DONE_FOLDER = "Completed import"
}
