package id.homebase.photobase.ui

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.video.playableContentType
import id.homebase.api.video.playableFileName
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.photobase.gallery.PhotoGalleryItem
import kotlinx.coroutines.flow.StateFlow

/**
 * Share as moment: the selection's originals, read from the Photos drive, go to a chat as one moment, each with its
 * Photos ID as its source hash (UPLOADS.md section 3.8), so the copy into my own library finds it already there.
 */
class PhotoMomentShare(
    /** The Moments in chat developer flag. */
    val enabled: StateFlow<Boolean>,
    val recipients: () -> List<RecipientGroupModel>,
    /** Null when the server has no original. */
    private val download: suspend (PhotoGalleryItem) -> String?,
    private val send: suspend (RecipientModel, description: String, List<AttachmentInput>) -> Unit,
    private val deleteFile: (path: String) -> Unit,
) {
    /** False, with nothing sent, when one of [items] has no original on the server. */
    suspend fun share(recipient: RecipientModel, description: String, items: List<PhotoGalleryItem>): Boolean {
        val downloaded = mutableListOf<String>()
        try {
            val attachments = items.map { item ->
                val path = download(item) ?: return false
                downloaded += path
                item.toAttachment(path)
            }
            send(recipient, description, attachments)
            return true
        } finally {
            // The send has encrypted its own copies by the time it returns.
            downloaded.forEach(deleteFile)
        }
    }
}

internal fun PhotoGalleryItem.toAttachment(path: String): AttachmentInput {
    val name = when (val info = payload.descriptorInfo()) {
        is DescriptorContent.ImageFile -> info.name
        is DescriptorContent.VideoFile -> info.name
        else -> null
    }
    return AttachmentInput(
        filePath = path,
        contentType = payload.playableContentType.orEmpty(),
        displayName = payload.playableFileName(name),
        sourceHash = uniqueId,
    )
}
