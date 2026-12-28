package id.homebase.core.ui.screens.card

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.PublicDriveReader
import id.homebase.api.client.identity.PublicIdentityRepository
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.client.profile.toProfileAttribute
import id.homebase.api.client.serverReason
import id.homebase.core.ui.screens.profile.visibleLinks
import id.homebase.api.common.OdinId
import id.homebase.api.util.compareStringUuId
import id.homebase.chat.profilecard.profileCardUrl
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.screens.profile.photoImageData
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "CardViewer"

data class PeerCard(val payload: CardPayload, val isAnother: Boolean)

/**
 * The [sent] card, from [files] read over peer from the owner's profile drive; without it, the card odin-js /card would show this viewer.
 * [publicFiles] are those anyone may read, null when that isn't known.
 */
internal suspend fun peerCard(
    odinId: String,
    files: List<HomebaseFile>,
    site: CardSiteDefaults,
    sent: SentCard,
    publicFiles: Set<Uuid>? = null,
    imageSrc: suspend (drive: Uuid, image: HomebaseImageData) -> String?,
): PeerCard = coroutineScope {
    // The server sends a reader no ACL and leaves out what it may not see; what it encrypts isn't public.
    val attributes = files.filter { it.fileMetadata.appData.fileType == ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE }
        .mapNotNull { file ->
            val attribute = file.toProfileAttribute() ?: return@mapNotNull null
            val visibility = when {
                attribute.isEncrypted -> ProfileVisibility.CONNECTED
                publicFiles == null || file.fileId in publicFiles -> ProfileVisibility.ANONYMOUS
                else -> ProfileVisibility.AUTHENTICATED
            }
            attribute.copy(visibility = visibility, acl = AccessControlList(visibility.wireValue))
        }
        .distinctBy { it.id }
    val pick = pickSentCard(attributes, sent)
    val card = pick.card
    Logger.i(tag = TAG) {
        "$odinId sent $sent, showing ${card?.priority}, another=${pick.isAnother}, of cards " +
            attributes.filter { it.type == ProfileAttributeTypes.PROFILE_CARD }.map { "${it.id} priority=${it.priority} encrypted=${it.isEncrypted}" }
    }
    val audience = if (pick.isCircle) CardAudience.Circle(id = "", label = card?.label.orEmpty()) else CardAudience.Public
    val overrides = card?.takeIf { it.design != null }?.overrides ?: CardOverrides.EMPTY
    val profileDrive = SystemDriveConstants.profileDrive.alias
    fun HomebaseImageData.srcAsync(drive: Uuid) = async { imageSrc(drive, this@srcAsync) }
    val photo = attributes.photoFor(audience)?.photoImageData()?.srcAsync(profileDrive)
    fun CardOwnPhoto.image() = files.firstOrNull { compareStringUuId(it.fileId.toString(), fileId) }?.cardPhotoImage(key)
    val own = overrides.ownPhoto?.image()?.srcAsync(profileDrive)
    val linkThumbs = attributes.filterNot { overrides.fields.hides(it, audience) }.visibleLinks(audience.viewer()).linkThumbs()
        .associate { it.fileId to it.image()?.let { image -> async { withTimeoutOrNull(EXTRA_PICTURE_TIMEOUT) { imageSrc(profileDrive, image) } } } }
    val header = site.header?.let { it.srcAsync(it.driveId) }
    val payload = buildCardPayload(
        odinId = odinId,
        attributes = attributes,
        design = card?.design ?: site.design ?: CardDesign.LINKS,
        photoSrc = photo?.await(),
        headerSrc = header?.await(),
        tagLine = site.tagLine,
        ownSrc = own?.await(),
        linkThumbSrcs = linkThumbs.mapNotNull { (fileId, src) -> src?.await()?.let { fileId to it } }.toMap(),
        audience = audience,
        overrides = overrides,
    )
    PeerCard(payload, pick.isAnother)
}

// The card waits for this read; without it a detail for anyone with a Homebase counts as public.
private val PUBLIC_READ_TIMEOUT = 5.seconds

// A link or post does without its picture rather than hold back the card, or the other posts.
private val EXTRA_PICTURE_TIMEOUT = 10.seconds

/** Someone else's card, read with this identity's own access: a connection's circles, or what any Homebase may read. */
class PeerCardLoader(
    private val driveQueryProvider: DriveQueryProvider,
    private val peerFiles: PeerFileByGlobalTransitProvider,
    private val publicIdentityRepository: PublicIdentityRepository,
    private val publicDrives: PublicDriveReader,
) {
    // The api client parses responses on the caller's dispatcher.
    suspend fun card(owner: OdinId, sent: SentCard): PeerCard = withContext(Dispatchers.Default) {
        val profileDrive = SystemDriveConstants.profileDrive.alias
        fun filesOf(vararg types: Int) = QueryBatchRequest(
            queryParams = FileQueryParams(fileType = types.toList()),
            resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = 1000, includeMetadataHeader = true),
        )
        val site = async { publicIdentityRepository.loadCardSiteDefaults(owner) }
        val publicFiles = async {
            attempt(TAG, "reading what $owner shows everyone") {
                withTimeoutOrNull(PUBLIC_READ_TIMEOUT) {
                    publicDrives.queryBatch(owner, profileDrive, filesOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE)).searchResults.mapTo(mutableSetOf()) { it.fileId }
                }
            }
        }
        val files = driveQueryProvider.queryBatch(profileDrive, filesOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE, CARD_PHOTO_FILE_TYPE, LINK_THUMB_FILE_TYPE), ownerOdinId = owner).searchResults
        peerCard(owner.domainName, files, site.await(), sent, publicFiles.await()) { drive, image ->
            imageSrc(owner, drive, image, CARD_IMAGE_MAX_EDGE)
        }
    }

    /** The posts anyone can see on [owner]'s home page, none when they can't be read. */
    suspend fun posts(owner: OdinId): List<CardPost> = withContext(Dispatchers.Default) {
        attempt(TAG, "reading $owner's posts") { loadCardPosts(owner.domainName, PublicPostDrives(owner, publicDrives)) }.orEmpty()
            .map { (post, image) ->
                async {
                    val src = image?.let { withTimeoutOrNull(EXTRA_PICTURE_TIMEOUT) { imageSrc(owner, it.driveId, it, CARD_POST_IMAGE_MAX_EDGE) } }
                    post.copy(image = src?.let(::CardImage))
                }
            }
            .awaitAll()
    }

    private suspend fun imageSrc(owner: OdinId, drive: Uuid, image: HomebaseImageData, maxEdge: Int): String? {
        fun read(thumbSize: Int?, version: Long?): suspend () -> ByteArray? = {
            peerFiles.payloadBytesByFileId(owner, drive, image.fileId, image.payloadKey, image.keyHeader, thumbSize, version)
        }
        return loadCardImageSrc(image, maxEdge, thumb = read(maxEdge, image.lastModified), payload = read(null, image.version))
    }
}

private class PublicPostDrives(private val owner: OdinId, private val drives: PublicDriveReader) : CardPostDrives {
    override suspend fun channelIds() = drives.driveIds(owner, FeedProtocol.ChannelDriveType)

    // The server sends no ACL here: that it answered at all is what makes these public.
    override suspend fun query(channelId: Uuid, request: QueryBatchRequest) = drives.queryBatch(owner, channelId, request).let { page ->
        val everyone = ServerMetadata(accessControlList = AccessControlList(ProfileVisibility.ANONYMOUS.wireValue))
        page.copy(searchResults = page.searchResults.map { it.copy(serverMetadata = everyone) })
    }

    override suspend fun payloadText(channelId: Uuid, fileId: Uuid, payload: PayloadDescriptor) = drives.payloadText(owner, channelId, fileId, payload)
}

sealed interface CardViewerFailure {
    data class Fetch(val kind: FailureKind, val reason: String?) : CardViewerFailure
    data class Page(val unsupported: Boolean) : CardViewerFailure
}

sealed interface CardViewerEvent {
    data class OpenConversation(val conversationId: Uuid) : CardViewerEvent
    data object ChatFailed : CardViewerEvent
}

data class CardViewerUiState(
    val shown: Boolean = false,
    val isAnotherCard: Boolean = false,
    val isCircleCard: Boolean = false,
    /** The colour at the page's top edge, null until it is known. */
    val groundArgb: Int? = null,
    val atTop: Boolean = true,
    val hasMoreBelow: Boolean = false,
    val canMessage: Boolean = false,
    val isOpeningChat: Boolean = false,
    val failure: CardViewerFailure? = null,
)

private val STAND_IN_POSTS_WAIT = 2.seconds

/** Someone else's card in the app, read only; the browser is the way out when it can't be shown here. */
class CardViewerViewModel(
    val owner: OdinId,
    private val loadCard: suspend (OdinId) -> PeerCard,
    private val loadPosts: suspend (OdinId) -> List<CardPost>,
    hostFactory: (odinId: String) -> CardHost,
    isConnected: Flow<Boolean>,
    private val openChat: suspend (OdinId) -> Uuid,
) : ViewModel() {
    val odinId: String = owner.domainName

    /** Not before [start]: creating a web view holds the main thread for as long as the screen takes to open. */
    val host: CardHost by lazy { hostFactory(odinId) }

    private val _uiState = MutableStateFlow(CardViewerUiState())
    val uiState: StateFlow<CardViewerUiState> = _uiState.asStateFlow()

    private val _openUrl = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val openUrl: SharedFlow<String> = _openUrl.asSharedFlow()

    private val _events = MutableSharedFlow<CardViewerEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<CardViewerEvent> = _events.asSharedFlow()

    private val started = CompletableDeferred<Unit>()
    private var hasStandIn = false
    private val readyCount = MutableStateFlow(0)
    private val postsSettled = MutableStateFlow(false)

    private var loadJob: Job? = null
    private var fetched = false
    private var pageFailed = false

    init {
        viewModelScope.launch { isConnected.collect { connected -> _uiState.update { it.copy(canMessage = connected) } } }
        load()
    }

    /** The screen has opened and shows the page from here on; with [hasStandIn] a picture of the card covers it until it is painted. */
    fun start(hasStandIn: Boolean) {
        if (started.isCompleted) return
        this.hasStandIn = hasStandIn
        viewModelScope.launch {
            host.events.collect { event ->
                when (event) {
                    is CardEvent.Ready -> readyCount.update { it + 1 }
                    is CardEvent.Edges -> _uiState.update { it.copy(groundArgb = event.topArgb) }
                    is CardEvent.Scrolled -> _uiState.update { it.copy(atTop = event.atTop, hasMoreBelow = event.more) }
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
        viewModelScope.launch {
            readyCount.filter { it > 0 }.collectLatest {
                // The picture has the posts, so a card shown without them would drop a row and grow it back.
                if (hasStandIn) withTimeoutOrNull(STAND_IN_POSTS_WAIT) { postsSettled.first { it } }
                withTimeoutOrNull(PAINT_TIMEOUT) { host.events.onSubscription { host.requestPaint() }.first { it is CardEvent.Painted } }
                    ?: Logger.w(tag = TAG) { "no paint reply after $PAINT_TIMEOUT" }
                host.probeEdges()
                host.watchScroll()
                _uiState.update { it.copy(shown = true) }
            }
        }
        started.complete(Unit)
    }

    fun message() {
        if (_uiState.value.isOpeningChat) return
        _uiState.update { it.copy(isOpeningChat = true) }
        viewModelScope.launch {
            val event = attempt(TAG, "opening the chat with $owner") { openChat(owner) }?.let(CardViewerEvent::OpenConversation) ?: CardViewerEvent.ChatFailed
            _uiState.update { it.copy(isOpeningChat = false) }
            _events.tryEmit(event)
        }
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
        readyCount.value = 0
        postsSettled.value = false
        _uiState.update { it.copy(shown = false, failure = null) }
        loadJob = viewModelScope.launch {
            // Not a child: a picture being decoded can't be cancelled, and would keep this load active behind its own failure.
            val posts = viewModelScope.async { loadPosts(owner) }
            try {
                val card = loadCard(owner)
                _uiState.update { it.copy(isAnotherCard = card.isAnother, isCircleCard = card.payload.audience == CardAudiencePayload(kind = "circle")) }
                fetched = true
                started.await()
                host.render(card.payload)
                if (card.payload.hidesPosts()) {
                    posts.cancel()
                } else {
                    val loaded = posts.await()
                    if (loaded.isNotEmpty()) host.render(card.payload.withPosts(loaded))
                }
                postsSettled.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                posts.cancel()
                Logger.w(tag = TAG, throwable = e) { "reading $owner's card failed" }
                _uiState.update { it.copy(failure = CardViewerFailure.Fetch(FailureKind.of(e), e.serverReason())) }
            }
        }
    }

    override fun onCleared() {
        if (started.isCompleted) host.dispose()
    }
}
