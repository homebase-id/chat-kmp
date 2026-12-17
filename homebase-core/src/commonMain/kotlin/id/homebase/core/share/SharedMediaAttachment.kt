package id.homebase.core.share

import id.homebase.api.video.VideoCompressionService
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.ui.screens.feed.PostComposeShareFlowState
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Wrap a shared file, already copied to a readable path, as the editor's per-attachment model. */
@OptIn(ExperimentalUuidApi::class)
private fun sharedMediaAttachment(path: String, mimeType: String): AttachmentPendingFile {
    val file = platformFileFromPath(path)
    return when {
        mimeType.startsWith("image/") ->
            AttachmentPendingFile.FileImage(Uuid.random(), file, sourceContentType = mimeType)
        VideoCompressionService.canRead(mimeType) ->
            AttachmentPendingFile.FileVideo(Uuid.random(), file, thumbnailBytes = null)
        else ->
            AttachmentPendingFile.File(Uuid.random(), file, sourceContentType = mimeType)
    }
}

/** The post composer's draft for a share of [files] (path to MIME type); null when Feed can't post all of it. */
fun feedShareDraft(text: String?, files: List<Pair<String, String>>): PostComposeShareFlowState.Draft? {
    if (!files.all { (_, mime) -> feedCanPost(mime) }) return null
    return PostComposeShareFlowState.Draft(files.map { (path, mime) -> sharedMediaAttachment(path, mime) }, text.orEmpty())
        .takeIf { it.attachments.isNotEmpty() || it.text.isNotBlank() }
}

// What the composer's own pickers take.
private fun feedCanPost(mimeType: String): Boolean =
    mimeType.startsWith("image/") || mimeType.startsWith("video/") || mimeType == "application/pdf"

