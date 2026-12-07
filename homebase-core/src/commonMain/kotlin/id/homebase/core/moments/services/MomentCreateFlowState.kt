package id.homebase.core.moments.services

import id.homebase.chat.conversationlist.AttachmentPendingFile
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.session.IdentityScoped

/**
 * In-memory hand-off between the moments compose screen and the audience
 * picker. The user composes (media + description), the draft lives here while
 * they hop to pick recipients, then the audience screen consumes it on Post
 * and clears.
 *
 * The draft holds the editor's full-fidelity per-attachment model
 * ([AttachmentPendingFile]) so navigating back from the audience picker can
 * rehydrate the composer with the same attachments the user picked, including
 * any video trim ranges and crop/draw edits. The audience VM converts to
 * `AttachmentInput` at post time.
 *
 * The comments-enabled toggle lives on the audience screen's UI state, not
 * here.
 *
 * Singleton-scoped so navigating back from audience → compose preserves the
 * draft. Cleared on successful post and on explicit cancel.
 */
class MomentCreateFlowState(private val shares: ShareContentProcessor) : IdentityScoped {

    data class Draft(
        val attachments: List<AttachmentPendingFile>,
        val description: String,
        val momentInstant: Instant? = null,
        val isMomentDateUserOverride: Boolean = false,
        // The incoming share the attachments came from, cleaned up by the post that reads them or a draft that replaces it.
        val share: SharedContentDescriptor? = null,
    )

    private val _draft = MutableStateFlow<Draft?>(null)
    val draft: StateFlow<Draft?> = _draft.asStateFlow()

    fun setDraft(draft: Draft) {
        _draft.getAndUpdate { draft }?.share?.takeIf { it != draft.share }?.let(shares::cleanup)
    }

    /** Detaches the draft's share for a post starting now; run the result once the post has read its files. */
    fun takeShareCleanup(): () -> Unit {
        val share = _draft.getAndUpdate { it?.copy(share = null) }?.share ?: return {}
        return { shares.cleanup(share) }
    }

    fun clear() {
        _draft.value = null
    }
}
