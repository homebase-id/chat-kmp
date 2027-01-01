package id.homebase.api.client.auth

import id.homebase.api.client.contacts.PublicAvatarRevisions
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
import kotlin.uuid.Uuid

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

    private var lastPhoto: Pair<Uuid, Long?>? = null

    init {
        scope.launch {
            eventBus.events.collect { event ->
                val odinId = _user.value?.odinId
                if (event is BackendEvent.PublicProfileContentPublished && odinId != null) {
                    // Cached for up to a week: the next read must fetch what the server just republished.
                    when (event.artifact) {
                        PublicProfileArtifact.ProfileImage -> publicProfileProviderCached.invalidateImage(odinId)
                        PublicProfileArtifact.ProfileCard -> publicProfileProviderCached.invalidateProfile(odinId)
                        PublicProfileArtifact.SiteData, PublicProfileArtifact.Unknown -> {}
                    }
                }
            }
        }
        scope.launch {
            ownProfileReader.changes.collect {
                _user.value?.odinId?.let { if (readProfile(it)) PublicAvatarRevisions.bump(it) }
            }
        }
    }

    /** This device just changed the public photo: the cached copy goes now, not at the server's later echo. */
    suspend fun ownPhotoChanged() {
        val odinId = _user.value?.odinId ?: return
        publicProfileProviderCached.invalidateImage(odinId)
    }

    suspend fun load(odinId: OdinId) {
        // Before the read: own-vs-peer rendering waits on the first session, not on the database.
        if (_user.value?.odinId != odinId) {
            _user.value = session(odinId, name = null)
        }
        readProfile(odinId)
    }

    /** Whether the picked picture is another one, or another version, than at the last read. */
    private suspend fun readProfile(odinId: OdinId): Boolean = readMutex.withLock {
        val profile = ownProfileReader.read(odinId) ?: return@withLock false
        // A sign-out during the read cleared the session, and it stays cleared.
        _user.update { current -> if (current?.odinId == odinId) session(odinId, profile.name) else current }
        val photo = profile.photo?.let { it.fileId to it.payload.version }
        (photo != lastPhoto).also { lastPhoto = photo }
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
