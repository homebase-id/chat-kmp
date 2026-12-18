package id.homebase.chat.widget.preview

import id.homebase.core.pdf.pdfPageViewerAvailable
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.audioContentTypeOfFile
import id.homebase.api.file.extensionForContentType
import id.homebase.api.file.isUntyped
import id.homebase.core.util.isWeb
import kotlin.uuid.Uuid

/** What a tap on a chat file chip previews, or null to download it: chat already shows images and plays videos inline. */
internal fun chatChipPreviewKind(
    contentType: String?,
    name: String,
    sizeBytes: Long?,
    web: Boolean = isWeb(),
    pdfAvailable: Boolean = pdfPageViewerAvailable,
): FilePreviewKind? =
    filePreviewKind(contentType, name, sizeBytes, web, pdfAvailable)?.takeIf { it == FilePreviewKind.Pdf || it == FilePreviewKind.Text || it == FilePreviewKind.Markdown }

/** A name for the decrypted copy that is unique to the payload and safe in a URI; the extension is the bytes' own. */
internal fun decryptedCopyName(fileId: Uuid, payloadKey: String, contentType: String?): String =
    "preview_${fileId}_${payloadKey.map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '_' }.joinToString("")}.${extensionForContentType(contentType)}"

// iOS decodes audio by its extension, and Android types its AAC .m4a as audio/mpeg.
internal suspend fun audioCopyNamedByItsBytes(path: String, fileOps: FileOperationsProvider): String {
    val bytesType = audioContentTypeOfFile(path, fileOps)
    if (isUntyped(bytesType)) return path
    val named = path.substringBeforeLast('.') + "." + extensionForContentType(bytesType)
    if (named == path) return named
    // An earlier decrypt of the same payload left this name: a move never replaces it.
    fileOps.deleteTempFile(named)
    return if (fileOps.moveFile(path, named)) named else path
}
