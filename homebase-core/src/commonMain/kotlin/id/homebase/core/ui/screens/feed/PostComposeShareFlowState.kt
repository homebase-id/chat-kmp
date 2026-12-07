package id.homebase.core.ui.screens.feed

import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.core.session.IdentityScoped
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** One-shot hand-off from the share sheet to the post composer; consumed once so a stale share never reappears. */
class PostComposeShareFlowState(private val shares: ShareContentProcessor) : IdentityScoped {

    data class Draft(val attachments: List<AttachmentPendingFile>, val text: String, val share: SharedContentDescriptor? = null)

    private val _pending = MutableStateFlow<Draft?>(null)

    fun setDraft(draft: Draft) {
        _pending.getAndUpdate { draft }?.share?.let(shares::cleanup)
    }

    fun consume(): Draft? = _pending.getAndUpdate { null }

    fun clear() {
        consume()?.share?.let(shares::cleanup)
    }
}
