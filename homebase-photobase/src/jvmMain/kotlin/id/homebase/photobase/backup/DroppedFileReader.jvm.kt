package id.homebase.photobase.backup

import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

actual fun droppedFileReader(): DroppedFileReader? = DroppedFileReader { dropped ->
    withContext(Dispatchers.IO) { readDropped(dropped.map(PlatformFile::file)) }
}

internal fun readDropped(roots: List<File>, leaveOut: Path? = null): DroppedFiles {
    val files = mutableListOf<DroppedFile>()
    var unreadable = 0
    for (root in roots) {
        val start = try {
            root.toPath().let { if (Files.isSymbolicLink(it)) it.toRealPath() else it }
        } catch (_: IOException) {
            unreadable++
            continue
        }
        Files.walkFileTree(
            start,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    if (dir.isPackage() || dir != start && (dir.isHidden() || dir == leaveOut)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && (file == start || !file.isHidden())) {
                        files += droppedFile(file.toFile(), attrs.lastModifiedTime().toMillis(), attrs.size())
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    unreadable++
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) unreadable++
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
    return DroppedFiles(files, unreadable)
}

private fun droppedFile(file: File, modifiedAtMs: Long, sizeBytes: Long) = DroppedFile(
    path = file.absolutePath,
    name = file.name,
    folder = file.absoluteFile.parentFile?.name?.ifEmpty { null },
    modifiedAtMs = modifiedAtMs,
    sizeBytes = sizeBytes,
)

private fun Path.isHidden() = fileName?.toString()?.startsWith(".") == true || runCatching { Files.isHidden(this) }.getOrDefault(false)

// macOS shows these folders as single files; inside are an app's own copies, not the user's photos.
private val PACKAGE_EXTENSIONS = setOf("photoslibrary", "photolibrary", "aplibrary", "migratedphotolibrary", "lrdata", "app", "bundle")

private fun Path.isPackage() = fileName?.toString()?.substringAfterLast('.', "")?.lowercase() in PACKAGE_EXTENSIONS
