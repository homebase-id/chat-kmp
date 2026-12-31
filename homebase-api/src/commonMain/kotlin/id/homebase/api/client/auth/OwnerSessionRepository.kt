package id.homebase.api.client.auth

import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.PublicProfileProviderCached
import id.homebase.api.client.websockets.PublicProfileArtifact
import id.homebase.api.common.OdinId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The signed-in user's session. Its name comes from [OwnProfileReader], so from the Profile drive
 * on the device: at [load], and again each time that drive lands a change. Nothing here asks the
 * server for the own profile.
 */
class OwnerSessionRepository internal constructor(
    private val ownProfileReader: OwnProfileReader,
    private val publicProfileProviderCached: PublicProfileProviderCached,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
) {

    private val _user = MutableStateFlow<OwnerSession?>(null)
    val user: StateFlow<OwnerSession?> = _user

    val ownName: Flow<String?> = user.map { it?.ownName }

    // One read at a time: a read begun before a change landed must not finish after a later one.
    private val readMutex = Mutex()

    init {
        scope.launch {
            eventBus.events.collect { event ->
                if (event is BackendEvent.PublicProfileContentPublished) {
                    onPublicProfileContentPublished(event.artifact)
                }
            }
        }
        scope.launch {
            ownProfileReader.changes.collect { _user.value?.odinId?.let { readName(it) } }
        }
    }

    /**
     * The server just republished one of our own derived public-profile artifacts (see
     * [BackendEvent.PublicProfileContentPublished] — always about the logged-in owner's own
     * identity, never a peer's). ProfileImage/ProfileCard are cached client-side in
     * [PublicProfileProviderCached] and must be dropped so the next read re-fetches instead of
     * serving up to a week-old entry.
     */
    private fun onPublicProfileContentPublished(artifact: PublicProfileArtifact) {
        val odinId = _user.value?.odinId ?: return
        scope.launch { invalidateCachedArtifact(odinId, artifact) }
    }

    /**
     * For the client that itself just wrote [artifact] (e.g. the avatar edit screen after an
     * upload/delete), so its own avatars repaint without waiting on the server's websocket echo.
     * [onPublicProfileContentPublished] above covers every other client, for which that echo is
     * the only signal available.
     */
    suspend fun reloadAfterOwnPublish(odinId: OdinId, artifact: PublicProfileArtifact) =
        invalidateCachedArtifact(odinId, artifact)

    private suspend fun invalidateCachedArtifact(odinId: OdinId, artifact: PublicProfileArtifact) {
        when (artifact) {
            PublicProfileArtifact.ProfileImage -> publicProfileProviderCached.invalidateImage(odinId)
            PublicProfileArtifact.ProfileCard -> publicProfileProviderCached.invalidateProfile(odinId)
            PublicProfileArtifact.SiteData, PublicProfileArtifact.Unknown -> {}
        }
    }

    suspend fun load(odinId: OdinId) {
        // Before the read: own-vs-peer rendering waits on the first session, not on the database.
        if (_user.value == null) {
            _user.value = session(odinId, name = null)
        }
        readName(odinId)
    }

    private suspend fun readName(odinId: OdinId) = readMutex.withLock {
        val profile = ownProfileReader.read() ?: return@withLock
        // A sign-out during the read cleared the session, and it stays cleared.
        _user.update { current -> if (current?.odinId == odinId) session(odinId, profile.name) else current }
    }

    private fun session(odinId: OdinId, name: ProfileAttribute?): OwnerSession = OwnerSession(
        odinId = odinId,
        displayName = name?.string(ProfileAttributeTypes.KEY_DISPLAY_NAME) ?: odinId.toString(),
        firstName = name?.string(ProfileAttributeTypes.KEY_GIVEN_NAME),
        surName = name?.string(ProfileAttributeTypes.KEY_SURNAME),
        profileImageFileId = null,
        profileImageFileKey = null,
        profileImagePreviewThumbnail = null,
        status = null,
    )

    fun clear() {
        _user.value = null
    }
}
