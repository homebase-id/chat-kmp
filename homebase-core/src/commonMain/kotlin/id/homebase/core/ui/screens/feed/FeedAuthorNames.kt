package id.homebase.core.ui.screens.feed

import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
import id.homebase.chat.data.ContactUiModel
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.widget.EmojiReaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    private var reactorLookups: Job? = null
    private var reactorsPending = mutableSetOf<OdinId>()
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

    // One roster at a time, six fetches at once: a popular post would otherwise fetch every profile together.
    // Feed authors don't queue behind it, and a cancelled id is fetched again when next asked for.
    fun resolveReactors(reactors: List<EmojiReaction>) {
        cancelReactors()
        val pending = reactors.map { it.odinId }.filterTo(mutableSetOf(), requested::add)
        reactorsPending = pending
        reactorLookups = scope.launch {
            val permits = Semaphore(6)
            pending.toList().forEach { id ->
                launch {
                    permits.withPermit { fetch(id) }
                    pending -= id
                }
            }
        }
    }

    fun cancelReactors() {
        reactorLookups?.cancel()
        requested -= reactorsPending
    }

    private fun resolveWire(raw: String?) {
        if (raw != null && OdinId.isValid(raw)) resolve(OdinId(raw))
    }

    private fun resolve(id: OdinId) {
        if (requested.add(id)) scope.launch { fetch(id) }
    }

    private suspend fun fetch(id: OdinId) {
        val name = try {
            lookup(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (!name.isNullOrBlank()) _names.update { it + (id to name) }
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
