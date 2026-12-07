package id.homebase.core.ui.screens.feed

import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.core.session.IdentityScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** One-shot hand-off from the share sheet to the post composer; consumed once so a stale share never reappears. */
class PostComposeShareFlowState : IdentityScoped {

    data class Draft(val attachments: List<AttachmentPendingFile>, val text: String)

    private val _pending = MutableStateFlow<Draft?>(null)

    fun setDraft(draft: Draft) {
        _pending.value = draft
    }

    fun consume(): Draft? = _pending.getAndUpdate { null }
}
