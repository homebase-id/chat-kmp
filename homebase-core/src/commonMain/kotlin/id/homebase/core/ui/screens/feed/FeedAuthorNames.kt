package id.homebase.core.ui.screens.feed

import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
import id.homebase.chat.data.ContactUiModel
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.widget.EmojiReaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// Names for feed identities (authors, commenters, reactors) that ContactService doesn't name; a non-contact
// costs a public-profile fetch. Each id is looked up once per instance; a failed or nameless lookup is not retried.
class FeedAuthorNames(
    private val scope: CoroutineScope,
    private val lookup: suspend (OdinId) -> String?,
) {
    constructor(scope: CoroutineScope, contactInfo: ContactInfoGateway) :
        this(scope, { contactInfo.displayName(it) })

    private val requested = mutableSetOf<OdinId>()
    // A popular post's roster would otherwise fetch every profile at once; feed authors never wait on it.
    private val reactorPermits = Semaphore(6)
    private val _names = MutableStateFlow<Map<OdinId, String>>(emptyMap())
    val names: StateFlow<Map<OdinId, String>> = _names.asStateFlow()

    fun resolveAuthorsOf(posts: List<FeedPostItem>) {
        posts.forEach { post ->
            // Embed and preview-comment authors are unvalidated wire data, and OdinId() throws on a non-domain.
            post.authorOdinId?.let(::resolve)
            resolveWire(post.embeddedPost?.authorOdinId)
            post.reactionPreview?.comments.orEmpty().forEach { resolveWire(it.odinId) }
        }
    }

    fun resolveCommentAuthors(comments: List<PostCommentItem>) {
        comments.mapNotNull { it.authorOdinId }.forEach(::resolve)
    }

    fun resolveReactors(reactors: List<EmojiReaction>) {
        reactors.forEach { resolve(it.odinId, reactorPermits) }
    }

    private fun resolveWire(raw: String?) {
        if (raw != null && OdinId.isValid(raw)) resolve(OdinId(raw))
    }

    private fun resolve(id: OdinId, permits: Semaphore? = null) {
        if (!requested.add(id)) return
        scope.launch {
            val fetch = suspend { runCatching { lookup(id) }.getOrNull() }
            val name = if (permits == null) fetch() else permits.withPermit { fetch() }
            if (!name.isNullOrBlank()) _names.update { it + (id to name) }
        }
    }

    companion object {
        // An unsaved connection's contact row is named by its domain, which must not hide a resolved name.
        fun withContactNames(resolved: Map<OdinId, String>, contacts: List<ContactUiModel>): MutableMap<OdinId, String> {
            val names = resolved.toMutableMap()
            contacts.forEach { if (it.name.isNotBlank() && it.name != it.odinId.domainName) names[it.odinId] = it.name }
            return names
        }
    }
}
