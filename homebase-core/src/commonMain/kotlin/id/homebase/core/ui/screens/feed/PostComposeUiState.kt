package id.homebase.core.ui.screens.feed

import id.homebase.api.client.link.LinkPreview
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.core.feed.services.EmbeddedPost

data class PostComposeUiState(
    val caption: String = "",
    val attachments: List<AttachmentPendingFile> = emptyList(),
    val selfOdinId: OdinId? = null,
    val selfName: String? = null,
    val embeddedAuthorName: String? = null,
    val isPosting: Boolean = false,
    val embeddedPost: EmbeddedPost? = null,
    val linkPreview: LinkPreview? = null,
) {
    val isRepost: Boolean get() = embeddedPost != null

    val hasDraft: Boolean
        get() = caption.isNotBlank() || attachments.isNotEmpty() || isRepost

    val canPost: Boolean
        get() = hasDraft && !isPosting
}
