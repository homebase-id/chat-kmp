package id.homebase.core.feed.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.BackendEvent.CircleNetworkEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.SecurityContext
import id.homebase.api.youauth.SecurityContextProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Which security context governs a post depends on who wrote it: the user's own post uses the local context,
// a followed identity's post needs *that peer's* context, because the grant deciding whether you may comment
// on their channel is the one THEY issued you. Never throws: any failure degrades to DenyReason.Unknown,
// which the UI can retry rather than treat as a hard denial.
class FeedPermissionService(
    private val securityContextProvider: SecurityContextProvider,
    private val credentialsManager: CredentialsManager,
    eventBus: EventBus,
    scope: CoroutineScope,
    // Feed's sign-in, read again when a start with a locked keychain couldn't.
    private val loadFeedSignIn: suspend () -> Unit = {},
    // The grants are read on it: a new sign-in asks again what the last one answered.
    feedSignIn: StateFlow<String?> = MutableStateFlow(null),
) {
    private suspend fun grants(): SecurityContextProvider = securityContextProvider.also { loadFeedSignIn() }


    companion object {
        private const val TAG = "FeedPermissionService"
    }

    // generation is bumped by every forget, so a fetch begun before one doesn't cache what it made stale.
    // stale holds contexts that may be out of date, read again on next use but kept for when that read fails.
    private data class Cache(
        val generation: Int = 0,
        val contexts: Map<OdinId, SecurityContext> = emptyMap(),
        val stale: Map<OdinId, SecurityContext> = emptyMap(),
    )

    private val cache = MutableStateFlow(Cache())
    // Serialises misses so a screenful of posts can't stampede the endpoint.
    private val fetchLock = Mutex()

    /** Emits each time cached grants are dropped; a verdict already shown should be asked for again. */
    val forgotten: Flow<Int> = cache.map { it.generation }.distinctUntilChanged()

    init {
        // What we may do on someone's posts is what they grant us, which a connection or circle change can change.
        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    is CircleNetworkEvent.ConnectionRequestAccepted -> forget(event.acceptedBy)
                    is CircleNetworkEvent.ConnectionRequestFinalized -> forget(event.identity)
                    is CircleNetworkEvent.IntroductionAccepted -> forget(event.recipient)
                    is CircleNetworkEvent.ConnectionChanged -> runCatching { OdinId(event.identity) }.getOrNull()?.let(::forget)
                    // Events missed while the socket was down aren't replayed.
                    is BackendEvent.ConnectionOnline ->
                        cache.update { Cache(it.generation + 1, stale = it.stale + it.contexts) }
                    else -> Unit
                }
            }
        }
        val builtWith = feedSignIn.value
        scope.launch { feedSignIn.dropWhile { it == builtWith }.collect { reset() } }
    }

    suspend fun canReact(post: FeedPostItem): CanReact = try {
        val self = credentialsManager.getActiveCredentials()?.domain
            ?: return CanReact.Denied(DenyReason.NotAuthenticated)

        // A file carrying neither author nor sender is an own-drive write; reading it as self is what an
        // absent sender means.
        val author = post.authorOdinId ?: self
        val channelDriveAlias =
            post.channelId.toUuidOrNull() ?: FeedProtocol.PublicChannelDriveAlias

        val context = try {
            contextFor(author, self)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // The user's own post is theirs to react to whatever the grants say: only a peer's needs them.
            if (author == self) null else throw t
        }

        evaluateCanReact(
            securityContext = context,
            channelDriveAlias = channelDriveAlias,
            postAuthor = author,
            loggedInIdentity = self,
            reactAccess = post.reactAccess,
            isAuthenticated = true,
            isOwner = context?.caller?.securityLevel.equals("owner", ignoreCase = true),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Logger.w(throwable = t, tag = TAG) { "canReact failed for post=${post.id}: ${t.message}" }
        CanReact.Denied(DenyReason.Unknown)
    }

    fun reset() {
        cache.update { Cache(it.generation + 1) }
    }

    private fun forget(identity: OdinId) {
        cache.update { Cache(it.generation + 1, it.contexts - identity, it.stale - identity) }
    }

    private suspend fun contextFor(identity: OdinId, self: OdinId): SecurityContext? {
        cache.value.contexts[identity]?.let { return it }
        // A failed fetch is deliberately not cached — it is transient, and caching it would pin
        // DenyReason.Unknown for the rest of the session.
        return fetchLock.withLock {
            val before = cache.value
            before.contexts[identity]?.let { return@withLock it }
            (if (identity == self) grants().getSecurityContext()
            else grants().getPeerSecurityContext(identity))
                ?.also { fetched ->
                    cache.update {
                        if (it.generation != before.generation) it
                        else Cache(it.generation, it.contexts + (identity to fetched), it.stale - identity)
                    }
                }
                ?: cache.value.stale[identity]
        }
    }
}
