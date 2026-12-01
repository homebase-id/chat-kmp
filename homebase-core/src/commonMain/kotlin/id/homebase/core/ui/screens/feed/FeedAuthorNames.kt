package id.homebase.core.ui.screens.feed

import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
import id.homebase.chat.data.ContactUiModel
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.authorOdinId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Names for post and repost authors that aren't in ContactService (followed or reposted identities).
// Each id is looked up once per instance; a failed or nameless lookup is not retried.
class FeedAuthorNames(
    private val scope: CoroutineScope,
    private val lookup: suspend (OdinId) -> String?,
) {
    constructor(scope: CoroutineScope, contactInfo: ContactInfoGateway) :
        this(scope, { contactInfo.displayName(it) })

    private val requested = mutableSetOf<OdinId>()
    private val _names = MutableStateFlow<Map<OdinId, String>>(emptyMap())
    val names: StateFlow<Map<OdinId, String>> = _names.asStateFlow()

    fun resolveAuthorsOf(posts: List<FeedPostItem>) {
        posts.forEach { post ->
            // Embed and preview-comment authors are unvalidated wire data, and OdinId() throws on a non-domain.
            val embedded = listOf(post.embeddedPost?.authorOdinId)
            val commenters = post.reactionPreview?.comments.orEmpty().map { it.odinId }
            listOfNotNull(post.authorOdinId).forEach(::resolve)
            (embedded + commenters).forEach(::resolveWire)
        }
    }

    fun resolveCommentAuthors(comments: List<PostCommentItem>) {
        comments.mapNotNull { it.authorOdinId }.forEach(::resolve)
    }

    private fun resolveWire(raw: String?) {
        if (raw != null && OdinId.isValid(raw)) resolve(OdinId(raw))
    }

    private fun resolve(id: OdinId) {
        if (!requested.add(id)) return
        scope.launch {
            val name = runCatching { lookup(id) }.getOrNull()
            if (!name.isNullOrBlank()) _names.update { it + (id to name) }
        }
    }

    companion object {
        // An unsaved connection's contact row is named by its domain, which must not hide a resolved name.
        fun withContactNames(resolved: Map<OdinId, String>, contacts: List<ContactUiModel>): MutableMap<OdinId, String> {
            val names = resolved.toMutableMap()
            contacts.forEach { if (it.name != it.odinId.domainName) names[it.odinId] = it.name }
            return names
        }
    }
}
