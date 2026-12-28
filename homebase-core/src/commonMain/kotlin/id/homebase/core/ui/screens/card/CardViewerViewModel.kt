package id.homebase.core.ui.screens.card

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.identity.PublicIdentityRepository
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.client.profile.toProfileAttribute
import id.homebase.api.client.serverReason
import id.homebase.api.common.OdinId
import id.homebase.api.util.compareStringUuId
import id.homebase.chat.profilecard.profileCardUrl
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.screens.profile.photoImageData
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

/** [isAnother] when [payload] isn't the card that was sent, which this viewer can't read. */
data class PeerCard(val payload: CardPayload, val isAnother: Boolean)

/** The [sent] card, from [files] read over peer from the owner's profile drive; without it, the card odin-js /card would show this viewer. */
internal suspend fun peerCard(
    odinId: String,
    files: List<HomebaseFile>,
    site: CardSiteDefaults,
    sent: SentCard,
    imageSrc: suspend (drive: Uuid, image: HomebaseImageData) -> String?,
): PeerCard = coroutineScope {
    // The server sends a reader no ACL and leaves out what it may not see, so all of it reads as public.
    val attributes = files.filter { it.fileMetadata.appData.fileType == ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE }
        .mapNotNull { it.toProfileAttribute()?.copy(visibility = ProfileVisibility.ANONYMOUS, acl = AccessControlList(ProfileVisibility.ANONYMOUS.wireValue)) }
        .distinctBy { it.id }
    val pick = pickSentCard(attributes, sent)
    val card = pick.card
    Logger.i(tag = TAG) {
        "$odinId sent $sent, showing ${card?.priority}, another=${pick.isAnother}, of cards " +
            attributes.filter { it.type == ProfileAttributeTypes.PROFILE_CARD }.map { "${it.id} priority=${it.priority} encrypted=${it.isEncrypted}" }
    }
    val audience = if (card?.isCircle == true) CardAudience.Circle(id = "", label = card.label.orEmpty()) else CardAudience.Public
    val overrides = card?.takeIf { it.design != null }?.overrides ?: CardOverrides.EMPTY
    // The public card is the same for everyone: what only the reader's circles may see isn't on it.
    val shown = if (audience == CardAudience.Public) attributes.filterNot { it.isEncrypted } else attributes
    val profileDrive = SystemDriveConstants.profileDrive.alias
    fun HomebaseImageData.srcAsync(drive: Uuid) = async { imageSrc(drive, this@srcAsync) }
    val photo = shown.photoFor(audience)?.photoImageData()?.srcAsync(profileDrive)
    val own = overrides.ownPhoto?.let { own ->
        files.firstOrNull { it.fileMetadata.appData.fileType == CARD_PHOTO_FILE_TYPE && compareStringUuId(it.fileId.toString(), own.fileId) }
            ?.cardPhotoImage(own.key)
    }?.srcAsync(profileDrive)
    val header = site.header?.let { it.srcAsync(it.driveId) }
    val payload = buildCardPayload(
        odinId = odinId,
        attributes = shown,
        design = card?.design ?: site.design ?: CardDesign.LINKS,
        photoSrc = photo?.await(),
        headerSrc = header?.await(),
        tagLine = site.tagLine,
        ownSrc = own?.await(),
        audience = audience,
        overrides = overrides,
    )
    PeerCard(payload, pick.isAnother)
}

/** Someone else's card, read with this identity's own access: a connection's circles, or what any Homebase may read. */
class PeerCardLoader(
    private val driveQueryProvider: DriveQueryProvider,
    private val peerFiles: PeerFileByGlobalTransitProvider,
    private val publicIdentityRepository: PublicIdentityRepository,
) {
    // The api client parses responses on the caller's dispatcher.
    suspend fun card(owner: OdinId, sent: SentCard): PeerCard = withContext(Dispatchers.Default) {
        val site = async { publicIdentityRepository.loadCardSiteDefaults(owner) }
        val files = driveQueryProvider.queryBatch(
            driveId = SystemDriveConstants.profileDrive.alias,
            request = QueryBatchRequest(
                queryParams = FileQueryParams(fileType = listOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE, CARD_PHOTO_FILE_TYPE)),
                resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = 1000, includeMetadataHeader = true),
            ),
            ownerOdinId = owner,
        ).searchResults
        peerCard(owner.domainName, files, site.await(), sent) { drive, image ->
            fun read(thumbSize: Int?, version: Long?): suspend () -> ByteArray? = {
                peerFiles.payloadBytesByFileId(owner, drive, image.fileId, image.payloadKey, image.keyHeader, thumbSize, version)
            }
            loadCardImageSrc(
                image, CARD_IMAGE_MAX_EDGE,
                thumb = read(CARD_IMAGE_MAX_EDGE, image.lastModified), payload = read(null, image.version),
            )
        }
    }
}

sealed interface CardViewerFailure {
    data class Fetch(val kind: FailureKind, val reason: String?) : CardViewerFailure
    data class Page(val unsupported: Boolean) : CardViewerFailure
}

data class CardViewerUiState(
    val shown: Boolean = false,
    val isAnotherCard: Boolean = false,
    val failure: CardViewerFailure? = null,
)

/** Someone else's card in the app, read only; the browser is the way out when it can't be shown here. */
class CardViewerViewModel(
    private val owner: OdinId,
    private val loadCard: suspend (OdinId) -> PeerCard,
    hostFactory: (odinId: String) -> CardHost,
) : ViewModel() {
    val odinId: String = owner.domainName
    val host: CardHost = hostFactory(odinId)

    private val _uiState = MutableStateFlow(CardViewerUiState())
    val uiState: StateFlow<CardViewerUiState> = _uiState.asStateFlow()

    private val _openUrl = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val openUrl: SharedFlow<String> = _openUrl.asSharedFlow()

    private var loadJob: Job? = null
    private var fetched = false
    private var pageFailed = false

    init {
        viewModelScope.launch {
            host.events.collect { event ->
                when (event) {
                    is CardEvent.Ready -> _uiState.update { it.copy(shown = true) }
                    is CardEvent.Link -> if (isWebUrl(event.href)) _openUrl.tryEmit(event.href) else Logger.w(tag = TAG) { "ignored non-web card link ${event.href}" }
                    // After the page loaded an error is the page's own, logged by the host; the card stays.
                    is CardEvent.Error -> if (!host.isLoaded.value) {
                        pageFailed = true
                        _uiState.update { it.copy(failure = CardViewerFailure.Page(event.unsupported)) }
                    }
                    else -> Unit
                }
            }
        }
        load()
    }

    // Both can have failed, though only the later shows; the host sends a payload it was given again once the page reloads.
    fun retry() {
        _uiState.update { it.copy(failure = null) }
        if (pageFailed) {
            pageFailed = false
            host.reload()
        }
        if (!fetched && loadJob?.isActive != true) load()
    }

    fun openInBrowser() {
        _openUrl.tryEmit(profileCardUrl(odinId))
    }

    private fun load() {
        loadJob?.cancel()
        _uiState.update { it.copy(shown = false, failure = null) }
        loadJob = viewModelScope.launch {
            try {
                val card = loadCard(owner)
                _uiState.update { it.copy(isAnotherCard = card.isAnother) }
                host.render(card.payload)
                fetched = true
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
