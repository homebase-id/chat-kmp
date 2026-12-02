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

/** Folders are walked without following links, so a link back up can't loop; hidden files and folders are left out unseen. */
internal fun readDropped(roots: List<File>): DroppedFiles {
    val files = mutableListOf<DroppedFile>()
    var unreadable = 0
    for (root in roots) {
        val start = root.toPath()
        Files.walkFileTree(
            start,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    if (dir != start && dir.isHidden()) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && !file.isHidden()) files += droppedFile(file.toFile(), attrs.lastModifiedTime().toMillis(), attrs.size())
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    unreadable++
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
    return DroppedFiles(files, unreadable)
}

internal fun droppedFile(file: File, modifiedAtMs: Long, sizeBytes: Long) = DroppedFile(
    path = file.absolutePath,
    name = file.name,
    folder = file.absoluteFile.parentFile?.name?.ifEmpty { null },
    modifiedAtMs = modifiedAtMs,
    sizeBytes = sizeBytes,
)

private fun Path.isHidden() = fileName?.toString()?.startsWith(".") == true || runCatching { Files.isHidden(this) }.getOrDefault(false)
