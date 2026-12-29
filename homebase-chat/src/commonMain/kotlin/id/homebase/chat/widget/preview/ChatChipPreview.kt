package id.homebase.chat.widget.preview

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.widget.mediaPayloads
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

/** One document the file preview shows. */
data class PreviewFile(val payloadKey: String, val name: String, val kind: FilePreviewKind)

// An older markdown document's name is its whole descriptor content, which appContent() returns.
internal fun PayloadDescriptor.documentName(): String = filename() ?: appContent()?.takeIf { it.isNotBlank() } ?: key

/** The message's documents the preview can show, in its order. Photos and videos have a viewer of their own. */
internal fun List<PayloadDescriptor>?.previewFiles(): List<PreviewFile> = mediaPayloads().filterNot { it.key in NOT_FILES }.mapNotNull {
    val name = it.documentName()
    val kind = filePreviewKind(it.contentType, name, it.bytesWritten)
    if (kind == null || kind == FilePreviewKind.Image || kind == FilePreviewKind.Video) null else PreviewFile(it.key, name, kind)
}

private val NOT_FILES = setOf(ChatProtocol.PAYLOAD_KEY_LINKS, ChatProtocol.PAYLOAD_KEY_LOCATION, ChatProtocol.PAYLOAD_KEY_AGENT_UI)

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
