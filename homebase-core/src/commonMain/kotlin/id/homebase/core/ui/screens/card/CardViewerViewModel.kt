package id.homebase.core.ui.screens.card

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.AclViewer
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.identity.PublicIdentityRepository
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.client.profile.toProfileAttribute
import id.homebase.api.client.serverReason
import id.homebase.api.common.OdinId
import id.homebase.api.util.compareStringUuId
import id.homebase.chat.profilecard.profileCardUrl
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.screens.profile.photoImageData
import id.homebase.core.ui.screens.profile.visiblePhoto
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "CardViewer"

/**
 * The card [files] (the owner's profile drive, read over peer) show this viewer, built as odin-js /card builds it: the
 * server already left out what the viewer may not see, so every attribute it sent is shown.
 */
internal suspend fun peerCardPayload(
    odinId: String,
    files: List<HomebaseFile>,
    site: CardSiteDefaults,
    imageSrc: suspend (drive: Uuid, image: HomebaseImageData) -> String?,
): CardPayload = coroutineScope {
    val attributes = files.filter { it.fileMetadata.appData.fileType == ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE }
        .mapNotNull { it.toProfileAttribute() }
        .distinctBy { it.id }
    val viewer = AclViewer(ProfileVisibility.OWNER)
    val card = pickCard(attributes)
    val overrides = card?.takeIf { it.design != null }?.overrides ?: CardOverrides.EMPTY
    val profileDrive = SystemDriveConstants.profileDrive.alias
    val photo = attributes.visiblePhoto(viewer)?.photoImageData()?.let { async { imageSrc(profileDrive, it) } }
    val own = overrides.ownPhoto?.let { own ->
        files.firstOrNull { it.fileMetadata.appData.fileType == CARD_PHOTO_FILE_TYPE && compareStringUuId(it.fileId.toString(), own.fileId) }
            ?.cardPhotoImage(own.key)
    }?.let { async { imageSrc(profileDrive, it) } }
    val header = site.header?.let { async { imageSrc(it.driveId, it) } }
    buildCardPayload(
        odinId = odinId,
        attributes = attributes,
        design = card?.design ?: site.design ?: CardDesign.LINKS,
        photoSrc = photo?.await(),
        headerSrc = header?.await(),
        tagLine = site.tagLine,
        ownSrc = own?.await(),
        audience = if (card?.isCircle == true) CardAudience.Circle(id = "", label = card.label.orEmpty()) else CardAudience.Public,
        overrides = overrides,
        viewer = viewer,
    )
}

/** Someone else's card, read with this identity's own access: a connection's circles, or what any Homebase may read. */
class PeerCardLoader(
    private val driveQueryProvider: DriveQueryProvider,
    private val peerDriveQueryProvider: PeerDriveQueryProvider,
    private val publicIdentityRepository: PublicIdentityRepository,
) {
    // The api client parses responses on the caller's dispatcher.
    suspend fun payload(owner: OdinId): CardPayload = withContext(Dispatchers.Default) {
        val site = async { publicIdentityRepository.loadCardSiteDefaults(owner) }
        val files = driveQueryProvider.queryBatch(
            driveId = SystemDriveConstants.profileDrive.alias,
            request = QueryBatchRequest(
                queryParams = FileQueryParams(fileType = listOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE, CARD_PHOTO_FILE_TYPE)),
                resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = 1000, includeMetadataHeader = true),
            ),
            ownerOdinId = owner,
        ).searchResults
        peerCardPayload(owner.domainName, files, site.await()) { drive, image -> imageSrc(owner, drive, image) }
    }

    // A thumbnail first; the payload when there is none, such as for an SVG.
    private suspend fun imageSrc(owner: OdinId, drive: Uuid, image: HomebaseImageData): String? {
        suspend fun read(thumbSize: Int?): ByteArray? = try {
            peerDriveQueryProvider.payloadBytes(owner, drive, image.fileId, image.payloadKey, image.keyHeader, thumbSize)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "card image ${image.fileId}/${image.payloadKey} of $owner (thumb $thumbSize) failed" }
            null
        }
        return read(CARD_IMAGE_MAX_EDGE)?.let { cardImageSrc(it) } ?: read(null)?.let { cardImageSrc(it) }
    }
}

sealed interface CardViewerFailure {
    data class Fetch(val kind: FailureKind, val reason: String?) : CardViewerFailure
    data class Page(val unsupported: Boolean) : CardViewerFailure
}

data class CardViewerUiState(
    val odinId: String,
    val shown: Boolean = false,
    val failure: CardViewerFailure? = null,
)

sealed interface CardViewerEvent {
    data class OpenUrl(val url: String) : CardViewerEvent
}

/** Someone else's card in the app, read only; the browser is the way out when it can't be shown here. */
class CardViewerViewModel(
    private val owner: OdinId,
    private val loadPayload: suspend (OdinId) -> CardPayload,
    hostFactory: (odinId: String) -> CardHost,
) : ViewModel() {
    val host: CardHost = hostFactory(owner.domainName)

    private val _uiState = MutableStateFlow(CardViewerUiState(owner.domainName))
    val uiState: StateFlow<CardViewerUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<CardViewerEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<CardViewerEvent> = _events.asSharedFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            host.events.collect { event ->
                when (event) {
                    is CardEvent.Ready -> _uiState.update { it.copy(shown = true) }
                    is CardEvent.Link -> _events.tryEmit(CardViewerEvent.OpenUrl(event.href))
                    // After the page loaded an error is the page's own, logged by the host; the card stays.
                    is CardEvent.Error -> if (!host.isLoaded.value) _uiState.update { it.copy(failure = CardViewerFailure.Page(event.unsupported)) }
                    else -> Unit
                }
            }
        }
        load()
    }

    fun retry() {
        if (_uiState.value.failure is CardViewerFailure.Page) host.reload()
        load()
    }

    fun openInBrowser() {
        _events.tryEmit(CardViewerEvent.OpenUrl(profileCardUrl(owner.domainName)))
    }

    private fun load() {
        loadJob?.cancel()
        _uiState.update { it.copy(shown = false, failure = null) }
        loadJob = viewModelScope.launch {
            try {
                host.render(loadPayload(owner))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "reading $owner's card failed" }
                _uiState.update { it.copy(failure = CardViewerFailure.Fetch(FailureKind.of(e), e.serverReason())) }
            }
        }
    }

    override fun onCleared() {
        host.dispose()
    }
}
