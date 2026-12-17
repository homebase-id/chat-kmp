package id.homebase.chat.services.builder

import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.util.isBlobUrl
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.conversationlist.sendContentType
import id.homebase.core.files.toUploadPath
import id.homebase.api.file.contentType
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.name

/**
 * Resolve a picked (already materialized) image [PlatformFile] into an
 * [AttachmentInput] for [MessageAttachmentBuilder]. Mirrors the FileImage branch
 * of MessageActionsHandler.addMessageWithFiles: real upload path + content-type
 * detection. Caller adds forceSticker via copy() if needed.
 *
 * [sourceContentType] is the type read off the ORIGINAL picked handle (see
 * [PlatformFile.contentType]). Pass it whenever the receiver is a pick-time sandbox
 * copy: the copy's name may carry no extension, and this receiver can otherwise only be
 * typed from that name (#1149).
 */
suspend fun PlatformFile.toImageAttachmentInput(
    fileOps: FileOperationsProvider,
    sourceContentType: String? = null,
): AttachmentInput {
    return AttachmentInput(
        filePath = toUploadPath(fileOps),
        contentType = sourceContentType ?: contentType(),
        displayName = name,
    )
}

/** A picked attachment as the builder's input, typed by [sendContentType]. */
suspend fun AttachmentPendingFile.toAttachmentInput(fileOps: FileOperationsProvider): AttachmentInput = when (this) {
    is AttachmentPendingFile.File -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = sendContentType(),
        displayName = file.name,
    )

    is AttachmentPendingFile.FileImage ->
        file.toImageAttachmentInput(fileOps, sendContentType()).copy(forceSticker = forceSticker)

    is AttachmentPendingFile.FileVideo -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = sendContentType(),
        displayName = sourceFileName ?: file.name,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        // Web-only ffmpeg input; not revoked here, it also backs the sent bubble's local preview.
        inputBlobUrl = playablePath?.takeIf { it.isBlobUrl() },
    )

    is AttachmentPendingFile.Gallery -> AttachmentInput(
        filePath = image.file.toUploadPath(fileOps),
        contentType = sendContentType(),
        displayName = image.fileName,
        forceSticker = forceSticker,
    )

    is AttachmentPendingFile.Audio -> AttachmentInput(
        filePath = audioFile.toUploadPath(fileOps),
        contentType = sendContentType(),
        displayName = audioFile.name,
        waveformFile = waveformFile?.toUploadPath(fileOps),
        audioLengthSeconds = lengthSeconds,
    )
}
