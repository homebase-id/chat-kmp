package id.homebase.core.ui.screens.feed

import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.contentType
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
import id.homebase.api.file.resolveContentType
import id.homebase.api.util.isBlobUrl
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.files.toUploadPath
import io.github.vinceglb.filekit.name

/** The editor's attachment as the post pipeline's input, as the chat send path maps it (`ConversationListViewModel.handleSendFile`). */
internal suspend fun AttachmentPendingFile.toAttachmentInput(fileOps: FileOperationsProvider): AttachmentInput = when (this) {
    is AttachmentPendingFile.File -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = file.contentType(),
        displayName = file.name,
    )

    is AttachmentPendingFile.FileImage -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = file.contentType(),
        displayName = file.name,
    )

    is AttachmentPendingFile.FileVideo -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = file.contentType(),
        displayName = file.name,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        inputBlobUrl = playablePath?.takeIf { it.isBlobUrl() },
    )

    is AttachmentPendingFile.Gallery -> AttachmentInput(
        filePath = image.file.toUploadPath(fileOps),
        contentType = resolveContentType(image.fileName),
        displayName = image.fileName,
    )

    is AttachmentPendingFile.Audio -> AttachmentInput(
        filePath = audioFile.toUploadPath(fileOps),
        contentType = detectContentTypeFromExtensionOrHint(audioFile.name),
        displayName = audioFile.name,
        waveformFile = waveformFile?.toUploadPath(fileOps),
        audioLengthSeconds = lengthSeconds,
    )
}
