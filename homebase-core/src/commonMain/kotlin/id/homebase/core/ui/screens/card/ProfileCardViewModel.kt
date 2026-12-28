package id.homebase.core.ui.screens.card

import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.client.FailureKind
import id.homebase.api.client.isRecoverablePermissionFailure
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.profilecard.CardRecipients
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.profilecard.CardSending
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.api.client.serverAnswer
import id.homebase.api.client.serverReason
import kotlinx.coroutines.flow.firstOrNull
import id.homebase.imageeditor.ui.CropResultBus
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.readBytes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.connections.CircleWithMembers
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.core.contacts.ConnectionService
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.identity.PublicIdentityRepository
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileRepository
import id.homebase.api.client.link.LinkPreviewProvider
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.common.OdinId
import id.homebase.api.util.compareStringUuId
import id.homebase.api.util.strictString
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.util.safeFileName
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.share.InAppShare
import id.homebase.core.share.ShareDestination
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.ui.screens.contactbook.UserCircleService
import id.homebase.core.ui.screens.contactbook.isPresentedByThisApp
import id.homebase.core.ui.screens.contactbook.isUserMadeCircle
import id.homebase.core.ui.screens.profile.LoadedProfileAttributes
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.core.ui.screens.profile.keepingCircles
import id.homebase.core.ui.screens.profile.keepingOtherCircles
import id.homebase.core.ui.screens.profile.restoreAcl
import id.homebase.core.ui.screens.profile.audience
import id.homebase.core.ui.screens.profile.photoImageData
import id.homebase.core.ui.screens.profile.saveWithAudience
import kotlin.coroutines.cancellation.CancellationException
import id.homebase.api.client.link.imageBytes
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlin.concurrent.Volatile
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import id.homebase.resources.MR
import id.homebase.resources.profile_card_background_colours_replaced_photo
import id.homebase.resources.profile_card_background_colours_replaced_wallpaper
import id.homebase.resources.profile_card_background_palette_replaced_photo
import id.homebase.resources.profile_card_background_palette_replaced_wallpaper
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.decodeToImageBitmap
import id.homebase.core.ui.screens.profile.computeAttributeEdit
import id.homebase.core.ui.screens.profile.AttributeEdit
import id.homebase.core.ui.screens.profile.toAcl
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val TAG = "ProfileCard"

private val EXPORT_TIMEOUT = 30.seconds
private val PAINT_TIMEOUT = 1.5.seconds
private val STEP_JOIN_WINDOW = 1.seconds
private const val MAX_UNDO_STEPS = 100
private val COVER_SHOWN_TIMEOUT = 0.5.seconds
private val INTRO_READY_TIMEOUT = 5.seconds
private val THUMB_DELETE_RETRIES = listOf(1.seconds, 5.seconds, 30.seconds)

class CardCover(val design: String, val image: ImageBitmap)

data class ProfileCardUiState(
    val savedDesign: String = CardDesign.LINKS,
    val previewDesign: String? = null,
    val isSavingDesign: Boolean = false,
    val loadFailed: Boolean = false,
    val isCardReady: Boolean = false,
    val cardFailed: Boolean = false,
    val cardUnsupported: Boolean = false,
    val isExporting: Boolean = false,
    val edges: Map<String, CardEvent.Edges> = emptyMap(),
    val paintedEdgeKey: String? = null,
    val isSwitchingDesign: Boolean = false,
    val cards: List<ProfileCard> = emptyList(),
    val selectedAudience: CardAudience = CardAudience.Public,
    val previewOverrides: CardOverrides? = null,
    val circleCardsSupported: Boolean = true,
    val hasLocalPublicDesign: Boolean = false,
    val isCardBusy: Boolean = false,
    val attributes: List<ProfileAttribute> = emptyList(),
    val headerImage: HomebaseImageData? = null,
    val circles: List<CardCircle> = emptyList(),
    val isContentBusy: Boolean = false,
    val isDeletingCircle: Boolean = false,
    val contentSaves: Int = 0,
    val contentFailures: Int = 0,
    val pendingPublic: ContentWrite? = null,
    val pendingNameless: ContentWrite? = null,
    val ownPhotoImages: Map<String, HomebaseImageData> = emptyMap(),
    val isUploadingOwnPhoto: Boolean = false,
    // The last pick was Shuffle, so no tile in the strip is marked; any other pick clears it.
    val shuffled: Boolean = false,
    val replacedBackdrop: ReplacedBackdrop? = null,
    val postsVersion: Int = 0,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val cardOwner: String? = null,
    val isSharePanelOpen: Boolean = false,
    val isSendPickerOpen: Boolean = false,
) {
    val ownPhotoImage: HomebaseImageData? get() = overrides.ownPhoto?.let { ownPhotoImages[it.fileId] }

    // The design the phone keeps, as the tap share sends it: the server may not have it yet.
    val cardLink: String? get() = cardOwner?.let { cardLinkUrl(it, savedDesign.takeIf { hasLocalPublicDesign }) }

    internal val contentItems: List<CardContentItem> get() = cardContentItems(attributes, circles, selectedAudience, selectedCard?.overrides?.fields)

    val selectedCard: ProfileCard? get() = cards.firstOrNull { it.audience == selectedAudience }
    val coverAvailable: Boolean get() = headerImage != null && selectedAudience == CardAudience.Public
    // The banner the card can draw by default: the cover only where it may show it (Public only).
    val bannerSource: String get() = when {
        coverAvailable -> CardHeaders.COVER
        attributes.photoFor(selectedAudience) != null -> CardHeaders.PHOTO
        else -> CardHeaders.NONE
    }
    private val baseDesign: String get() = selectedCard?.takeIf { it.audience is CardAudience.Circle }?.design ?: savedDesign
    val design: String get() = previewDesign ?: baseDesign
    val savedOverrides: CardOverrides get() = selectedCard?.overrides ?: CardOverrides.EMPTY
    val overrides: CardOverrides get() = previewOverrides ?: savedOverrides
    val hasUnsavedChanges: Boolean
        get() = (previewDesign != null && previewDesign != baseDesign) ||
            (previewOverrides != null && previewOverrides != savedOverrides)
    val isCircleReadOnly: Boolean get() = isCircleSelected && !circleCardsSupported
    private val hasStoredCard: Boolean
        get() = selectedCard?.let { !it.isDefault || (it.audience == CardAudience.Public && hasLocalPublicDesign) } ?: false
    val isUnsavedCard: Boolean get() = selectedCard != null && !hasStoredCard
    val deletableCircle: CardCircle?
        get() = (selectedAudience as? CardAudience.Circle)
            ?.let { selected -> circles.firstOrNull { compareStringUuId(it.id, selected.id) } }
            ?.takeIf { it.deletable }
    val isCircleSelected: Boolean get() = selectedAudience is CardAudience.Circle
    internal val edgeKey: String get() = "${audienceKey(selectedAudience)}/$design"
    private val paletteGround: Int? get() = overrides.palette?.ground?.let(::hexToArgb)
    val cardTopArgb: Int? get() = edges[edgeKey]?.topArgb ?: paletteGround
    val cardBottomArgb: Int? get() = edges[edgeKey]?.bottomArgb ?: paletteGround

    // The editor's ground shows under the live view, so it keeps the painted card's colour until the next design paints.
    val paintedBottomArgb: Int? get() = edges[paintedEdgeKey ?: edgeKey]?.bottomArgb ?: paletteGround
    val canShare: Boolean get() = isCardReady && !isExporting
    // The picker closes the share panel, so the only export under it is the send.
    val isSendingInChat: Boolean get() = isSendPickerOpen && isExporting
    val canSaveDesign: Boolean get() = hasUnsavedChanges && !isSavingDesign && !isCardBusy && !isCircleReadOnly && !isUploadingOwnPhoto
}

data class CardCircle(
    val id: String,
    val name: String,
    val emoji: String? = null,
    val deletable: Boolean = false,
    val memberCount: Int = 0,
)

internal fun List<CardCircle>.emojiOf(audience: CardAudience): String? =
    (audience as? CardAudience.Circle)?.let { circle -> firstOrNull { compareStringUuId(it.id, circle.id) }?.emoji }

data class ContentWrite(
    val type: String,
    val data: JsonObject,
    val audience: ProfileAudience,
    val existing: ProfileAttribute?,
    val itemLabel: String,
    val announce: Boolean = false,
    val removal: Boolean = false,
    val thumb: LinkThumbEdit? = null,
)

// Null on a write keeps the stored thumbnail.
sealed interface LinkThumbEdit {
    class Picked(val read: suspend () -> ByteArray) : LinkThumbEdit
    data object FromPage : LinkThumbEdit
    data object Removed : LinkThumbEdit
}

data class ReplacedBackdrop(val kind: String, val byPalette: Boolean) {
    fun note(): StringResource = when {
        byPalette && kind == CardBackgrounds.PHOTO -> MR.string.profile_card_background_palette_replaced_photo
        byPalette -> MR.string.profile_card_background_palette_replaced_wallpaper
        kind == CardBackgrounds.PHOTO -> MR.string.profile_card_background_colours_replaced_photo
        else -> MR.string.profile_card_background_colours_replaced_wallpaper
    }
}

/** Card sends that ended after their card closed, for the app's own snackbar. */
object OutlivedCardSends {
    private val queue = Channel<CardSendEvent>(Channel.BUFFERED)
    val outcomes: Flow<CardSendEvent> = queue.receiveAsFlow()

    fun offer(event: CardSendEvent) {
        queue.trySend(event)
    }
}

sealed interface CardSendEvent {
    data class Sent(val chats: Int, val failed: Int) : CardSendEvent
    data object Failed : CardSendEvent
}

sealed interface ProfileCardEvent {
    data class ShareImage(val path: String, val fileName: String) : ProfileCardEvent
    data class OpenLink(val url: String) : ProfileCardEvent
    data object CardFailed : ProfileCardEvent
    data object ShareFailed : ProfileCardEvent
    data object DesignSaved : ProfileCardEvent
    data object DesignSaveFailed : ProfileCardEvent
    data object CircleCardsUnsupported : ProfileCardEvent
    data object ContentSaveFailed : ProfileCardEvent
    data object NeedsPermission : ProfileCardEvent
    data object CircleDeleteFailed : ProfileCardEvent
    data object ImportUndoExpired : ProfileCardEvent
    data class AudienceChanged(val itemLabel: String, val nowPublic: Boolean) : ProfileCardEvent
    data object ContentRemovedFromCard : ProfileCardEvent
    data class NavigateToCropper(val requestId: Uuid) : ProfileCardEvent
    data class OwnPhotoFailed(val kind: FailureKind, val reason: String?) : ProfileCardEvent
    data class LinkImageFailed(val kind: FailureKind, val reason: String?) : ProfileCardEvent
    data object LinkPageImageMissing : ProfileCardEvent
}

enum class OwnPhotoUse { BACKGROUND, BANNER }

interface ProfileCardSource {
    suspend fun odinId(): OdinId
    suspend fun attributes(): List<ProfileAttribute>
    suspend fun siteDefaults(odinId: OdinId): CardSiteDefaults
    suspend fun posts(odinId: OdinId): List<CardPostEntry>
    suspend fun imageSrc(image: HomebaseImageData, maxEdge: Int): String?
    suspend fun writeShareImage(png: ByteArray): String
    /** The apps that can take the card picture: those turned on. */
    val inAppDestinations: List<ShareDestination>
    /** Opens [destination]'s composer with the card picture and [text], staged as a share of its own; false when it can't take them. */
    suspend fun openInApp(destination: ShareDestination, png: ByteArray, fileName: String, text: String): Boolean
    suspend fun storedTiles(owner: String): Map<String, StoredTile>
    suspend fun storeTile(owner: String, key: String, payloadHash: String, image: ImageBitmap)
    suspend fun retainTiles(owner: String, keys: Set<String>)
    suspend fun savedDesign(): String?
    suspend fun saveDesign(design: String)
    /** Writes the public card attribute; a no-op on a server that doesn't know the type. */
    suspend fun savePublicCard(design: String, overrides: CardOverrides?, known: List<ProfileCard>?): ProfileCard?
    val supportsCircleCards: Boolean
    suspend fun circles(): List<CardCircle>
    suspend fun deleteCircle(circleId: String, removeMembers: Boolean)
    /** Every circle the server holds, disabled, other apps' and system ones included. */
    suspend fun serverCircleIds(): Set<String>
    suspend fun saveCircleCard(card: ProfileCard): ProfileCard?
    suspend fun saveProfileAttribute(type: String, data: JsonObject, audience: ProfileAudience, existing: ProfileAttribute?): ProfileAttribute
    /** Puts [previous]'s exact ACL back on [current], which is the same attribute after a later write. */
    suspend fun restoreProfileAttribute(current: ProfileAttribute, previous: ProfileAttribute): ProfileAttribute
    suspend fun deleteProfileAttribute(attribute: ProfileAttribute): Boolean
    suspend fun pageImage(url: String): ByteArray?
}

class DefaultProfileCardSource(
    private val ownerSessionRepository: OwnerSessionRepository,
    private val profileRepository: ProfileRepository,
    private val publicIdentityRepository: PublicIdentityRepository,
    private val imageLoader: HomebaseImageLoader,
    private val fileOperations: FileOperationsProvider,
    private val driveQueryProvider: DriveQueryProvider,
    private val payloadReader: PayloadReader,
    private val cardPreferences: CardPreferences,
    private val cardRepository: CardRepository,
    private val connectionProvider: ConnectionNetworkProvider,
    private val connectionService: ConnectionService,
    private val userCircles: UserCircleService,
    private val tileStore: CardTileStore,
    private val inAppShare: InAppShare,
    private val feedPreferences: FeedPreferences,
    private val linkPreviewProvider: LinkPreviewProvider,
) : ProfileCardSource {
    override suspend fun odinId(): OdinId = ownerSessionRepository.user.filterNotNull().first().odinId

    // The api client parses responses on the caller's dispatcher, which here is Main.
    override suspend fun attributes(): List<ProfileAttribute> =
        withContext(Dispatchers.Default) { profileRepository.loadAttributes() }

    override suspend fun siteDefaults(odinId: OdinId): CardSiteDefaults =
        withContext(Dispatchers.Default) { publicIdentityRepository.loadCardSiteDefaults(odinId) }

    override suspend fun posts(odinId: OdinId): List<CardPostEntry> =
        withContext(Dispatchers.Default) { loadCardPosts(odinId.domainName, postDrives) }

    override suspend fun imageSrc(image: HomebaseImageData, maxEdge: Int): String? =
        withContext(Dispatchers.Default) { loadCardImageSrc(image, imageLoader, maxEdge) }

    private val postDrives = object : CardPostDrives {
        override suspend fun channelIds(): List<Uuid> =
            driveQueryProvider.getChannelDrives().map { it.targetDrive.alias }

        override suspend fun query(channelId: Uuid, request: QueryBatchRequest) =
            driveQueryProvider.queryBatch(channelId, request)

        override suspend fun payloadText(channelId: Uuid, fileId: Uuid, key: String): String? =
            payloadReader.bytesWithServerKey(PayloadLocation.Own(channelId, fileId), key)?.decodeToString()
    }

    override suspend fun writeShareImage(png: ByteArray): String =
        fileOperations.writeBytesToShareOutboundFile(png, ".png")

    override val inAppDestinations: List<ShareDestination>
        get() = listOfNotNull(
            ShareDestination.Feed.takeIf { feedPreferences.iconVisible.value },
        )

    override suspend fun openInApp(destination: ShareDestination, png: ByteArray, fileName: String, text: String): Boolean =
        inAppShare.open(destination, writeShareImage(png), "image/png", safeFileName(fileName), text)

    override suspend fun storedTiles(owner: String) = tileStore.read(owner)

    override suspend fun storeTile(owner: String, key: String, payloadHash: String, image: ImageBitmap) =
        tileStore.write(owner, key, payloadHash, image)

    override suspend fun retainTiles(owner: String, keys: Set<String>) = tileStore.retain(owner, keys)

    override suspend fun savedDesign(): String? = cardPreferences.design.value

    override suspend fun saveDesign(design: String) = cardPreferences.setDesign(design)

    override suspend fun savePublicCard(design: String, overrides: CardOverrides?, known: List<ProfileCard>?) =
        cardRepository.savePublicCard(design, overrides, known)

    override val supportsCircleCards: Boolean get() = cardRepository.supportsCircleCards

    override suspend fun circles(): List<CardCircle> =
        withContext(Dispatchers.Default) { contactsCircles(connectionProvider.getCirclesWithMembers(), connectionService::changesHere) }

    override suspend fun deleteCircle(circleId: String, removeMembers: Boolean) =
        userCircles.delete(circleId, removeMembers)

    override suspend fun serverCircleIds(): Set<String> =
        withContext(Dispatchers.Default) { connectionProvider.getCirclesWithMembers().map { it.circle.id }.toSet() }

    override suspend fun saveCircleCard(card: ProfileCard) = cardRepository.saveCircle(card)

    override suspend fun saveProfileAttribute(
        type: String,
        data: JsonObject,
        audience: ProfileAudience,
        existing: ProfileAttribute?,
    ) = profileRepository.saveWithAudience(type, data, audience, existing)

    override suspend fun restoreProfileAttribute(current: ProfileAttribute, previous: ProfileAttribute) =
        profileRepository.restoreAcl(current, previous)

    override suspend fun deleteProfileAttribute(attribute: ProfileAttribute) =
        profileRepository.delete(attribute.id, attribute.versionTag)

    override suspend fun pageImage(url: String): ByteArray? =
        withContext(Dispatchers.Default) { linkPreviewProvider.getLinkPreview(url)?.imageBytes() }
}

internal fun contactsCircles(circles: List<CircleWithMembers>, changesHere: (RedactedCircleDefinition) -> Boolean): List<CardCircle> =
    circles
        .filter { it.circle.isPresentedByThisApp() && !it.circle.disabled }
        .map {
            CardCircle(
                it.circle.id,
                it.circle.name,
                it.circle.emoji?.takeIf(String::isNotBlank),
                deletable = it.circle.isUserMadeCircle() && changesHere(it.circle),
                memberCount = it.members.size + it.pendingMembers.size,
            )
        }
        .distinctBy { it.id.lowercase() }
        .sortedBy { it.name.lowercase() }

private data class CardContent(
    val odinId: OdinId,
    val attributes: List<ProfileAttribute>,
    val siteDefaults: CardSiteDefaults,
    val photo: HomebaseImageData?,
)

private data class ImageKey(
    val driveId: Uuid,
    val fileId: Uuid,
    val payloadKey: String,
    val lastModified: Long?,
    val maxEdge: Int,
)

/**
 * Owns the pre-warmed [host] for the part of the graph that can open the card (Settings), so the
 * card screen only attaches it; [onCleared] disposes it. The host is built by
 * [startHost], not here, so the owning screen decides when its cost lands.
 */
class ProfileCardViewModel(
    private val source: ProfileCardSource,
    private val photos: CardPhotoStore? = null,
    private val cropResultBus: CropResultBus? = null,
    val permission: ExtendPermissionViewModel? = null,
    private val cardSender: CardSending? = null,
    private val hostFactory: (odinId: String) -> CardHost,
) : ViewModel() {
    val canSendInChat: Boolean get() = cardSender != null

    private val _host = MutableStateFlow<CardHost?>(null)
    val host: StateFlow<CardHost?> = _host.asStateFlow()

    private val _uiState = MutableStateFlow(ProfileCardUiState())
    val uiState: StateFlow<ProfileCardUiState> = _uiState.asStateFlow()

    // A still of the live card, which the next opening slides in with while the native view attaches.
    private val _cover = MutableStateFlow<CardCover?>(null)
    val cover: StateFlow<CardCover?> = _cover.asStateFlow()

    // The editor re-renders the card in place; a still of the outgoing design covers it until the new one paints.
    private val _designCover = MutableStateFlow<ImageBitmap?>(null)
    val designCover: StateFlow<ImageBitmap?> = _designCover.asStateFlow()
    private val shownDesignCover = MutableStateFlow<ImageBitmap?>(null)

    // Only the editor draws the design cover, so elsewhere a switch must not wait for it to show.
    private var designCoverDrawn = false

    fun onDesignCoverDrawn(drawn: Boolean) {
        designCoverDrawn = drawn
    }

    fun onDesignCoverShown(cover: ImageBitmap) {
        shownDesignCover.value = cover
    }
    private var designSwitchJob: Job? = null

    private val _events = MutableSharedFlow<ProfileCardEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ProfileCardEvent> = _events.asSharedFlow()

    // The card screen takes these while it shows; the rest go to the app, as the view model outlives the card.
    private val _sendEvents = Channel<CardSendEvent>(Channel.BUFFERED, onUndeliveredElement = OutlivedCardSends::offer)
    val sendEvents: Flow<CardSendEvent> = _sendEvents.receiveAsFlow()

    @Volatile
    private var cardShown = false

    private var content: CardContent? = null
    private var siteDefaults: CardSiteDefaults? = null
    private val readyCount = MutableStateFlow(0)
    private var coverStale = false
    private var lastRendered: CardPayload? = null
    private var renderDeferredByExport = false
    private val imageSrcs = mutableMapOf<ImageKey, Deferred<String?>>()
    private val failedImages = mutableSetOf<ImageKey>()
    private var posts: List<CardPost> = emptyList()
    private var postsFresh = false
    private val refusedFields = mutableSetOf<CardAudience>()
    // A read only knows the fields edits whose write finished before it started.
    private val fieldsEdited = mutableMapOf<String, Int>()
    private val fieldsWritten = mutableMapOf<String, Int>()
    private var cardSaves = 0
    private var circles: List<CardCircle> = emptyList()
    private var audienceUndo: ProfileAttribute? = null
    private val templateLock = Mutex()
    private val fieldsLock = Mutex()
    private var shownBefore = false
    private val tileHashes = mutableMapOf<String, String>()
    private val payloadHashes = mutableMapOf<String, Pair<CardPayload, String>>()
    private var storedTilesJob: Job? = null
    private val _introTiles = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    val introTiles: StateFlow<Map<String, ImageBitmap>> = _introTiles.asStateFlow()
    private var hostJob: Job? = null
    private var reloadJob: Job? = null
    private var reloadingPage = false
    private var capturingTiles = false
    private var loadJob: Job? = null
    private var postsJob: Job? = null
    private var renderJob: Job? = null
    private val ownPhotoCleanup = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var cropping = false
    private var circlesRead = false
    private var editGeneration = 0

    init {
        if (permission != null) {
            addCloseable(permission)
            viewModelScope.launch { permission.permissionsGranted.filter { it }.collect { retryRefusedWrites() } }
            viewModelScope.launch { permission.cancelled.collect { dropRefusedWrites() } }
        }
        load()
        storedTilesJob = viewModelScope.launch {
            val stored = attempt("reading the stored tiles") { source.storedTiles(source.odinId().domainName) }.orEmpty()
            stored.forEach { (key, tile) -> tileHashes.getOrPut(key) { tile.payloadHash } }
            _introTiles.update { live -> stored.mapValues { it.value.image } + live }
        }
    }

    fun startHost() {
        if (hostJob != null) return
        hostJob = viewModelScope.launch {
            val host = hostFactory(source.odinId().domainName)
            _host.value = host
            observeHost(host)
            lastRendered?.let(host::render)
        }
    }

    fun onDesignSelected(design: String) {
        val state = _uiState.value
        if (design == state.design) return
        // The banner default stored for a card that can't show the cover isn't the owner's pick, so it doesn't follow to another layout.
        val autoBanner = state.design in CardDesign.BANNER_DESIGNS && !state.coverAvailable && state.overrides.header == CardHeader(CardHeaders.BANNER, state.bannerSource)
        val kept = if (autoBanner && design !in CardDesign.BANNER_DESIGNS) state.overrides.copy(header = null) else state.overrides
        val switched = if (kept.isEmpty() && state.previewOverrides == null && !autoBanner) null else kept.switchedTo(design).readableOn(design)
        // A banner layout defaults to the home page cover, which a circle card can't show.
        val drawable = if (design !in CardDesign.BANNER_DESIGNS || state.coverAvailable || switched?.header?.source != null) switched
        else (switched ?: CardOverrides.EMPTY).with(CardOption.HEADER_SOURCE, state.bannerSource, design = design)
        switchDesign(design, drawable)
    }

    internal fun onThemeSelected(theme: CardTheme) = editOverrides(covered = true) { it.withTheme(theme, _uiState.value.design) }

    fun onShuffle() {
        val state = _uiState.value
        if (state.isSavingDesign) return
        editOverrides(covered = true) { it.shuffled(state.design) }
        _uiState.update { it.copy(shuffled = true) }
    }

    private fun switchDesign(design: String, overrides: CardOverrides?) {
        recordStep()
        showDesign(design, overrides)
    }

    private fun showDesign(design: String?, overrides: CardOverrides?) {
        _uiState.update { it.copy(previewDesign = design, previewOverrides = overrides, shuffled = false, replacedBackdrop = null) }
        designSwitchJob?.cancel()
        designSwitchJob = viewModelScope.launch {
            coverOutgoingDesign()
            // Nothing new to paint means no paint reply to lift the still.
            render { _uiState.update { it.copy(isSwitchingDesign = false) } }
        }
    }

    fun onOptionSelected(option: CardOption, value: String?) = editOverrides(step = "option $option") {
        val state = _uiState.value
        val edited = it.with(option, value, CardDesignSpecs.of(state.design)?.presetOrder ?: CardDesignSpecs.ORDERED_KINDS, state.design)
        // A first banner uses the home page cover where the card may show it (Public only).
        if (option == CardOption.HEADER_LAYOUT && value == CardHeaders.BANNER && it.header?.source == null) edited.with(CardOption.HEADER_SOURCE, state.bannerSource, design = state.design) else edited
    }

    // A switch flipped is a step of its own, joined to no drag before or after it.
    fun onBackdropSelected(kind: String, backdrop: CardBackdrop) {
        val current = _uiState.value.overrides.backdrop
        val flipped = backdrop.noise != current?.noise || backdrop.animate != current?.animate
        editOverrides(step = if (flipped) null else "backdrop $kind") { it.withBackdrop(kind, backdrop) }
    }

    internal fun onStyleSelected(style: ResolvedCardStyle) =
        editReplacingBackdrop(byPalette = true, covered = true) { it.withPalettePick(style, _uiState.value.design) }

    private fun editReplacingBackdrop(byPalette: Boolean, covered: Boolean = false, step: String? = null, edit: (CardOverrides) -> CardOverrides) {
        val before = _uiState.value.overrides.background
        val ongoing = _uiState.value.replacedBackdrop
        editOverrides(covered, step, edit)
        if (before.coversColours() && _uiState.value.overrides.background != before) {
            val replaced = ReplacedBackdrop(before!!, byPalette)
            replacementStep = stepCount
            _uiState.update { it.copy(replacedBackdrop = replaced) }
        } else if (ongoing != null && replacementStep == stepCount) {
            // A colour drag joined to the replacing step keeps its note.
            _uiState.update { it.copy(replacedBackdrop = ongoing) }
        }
    }

    fun onCustomColours(colours: CardPalette) {
        val design = _uiState.value.design
        val shown = _uiState.value.overrides.pickedColours(design)
        val covered = !colours.ground.equals(shown.ground, ignoreCase = true) || !colours.ink.equals(shown.ink, ignoreCase = true)
        editReplacingBackdrop(byPalette = false, step = "colours") { o -> o.withCustomColours(colours, design).let { if (covered) it.plainIfOver(o.background, design) else it } }
    }

    // Text and accent together, so a fix is one undo step.
    internal fun onColourFix(fix: ColourFix) {
        val design = _uiState.value.design
        // The accent first: the ink edit re-checks a preset gradient, which must see the fixed accent.
        editOverrides { o ->
            val accented = fix.accent?.let { o.with(CardOption.ACCENT, it) } ?: o
            fix.ink?.let { accented.withCustomColours(accented.pickedColours(design).copy(ink = it), design) } ?: accented
        }
    }

    fun onButtonColours(colours: CardPalette) = editOverrides(step = "button colours") { it.withButtonColours(colours, _uiState.value.design) }

    fun onBlockOrderChanged(kinds: List<String>?) = editOverrides { it.withBlockOrder(kinds) }

    fun onOwnPhotoPicked(file: PlatformFile, use: OwnPhotoUse) {
        val bus = cropResultBus ?: return
        if (_uiState.value.isUploadingOwnPhoto) return
        val audience = _uiState.value.selectedAudience
        val edit = editGeneration
        viewModelScope.launch {
            val bytes = try {
                file.readBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch ownPhotoFailed("reading the picked photo", e)
            }
            if (edit != editGeneration) return@launch
            val requestId = Uuid.random()
            bus.postSource(requestId, bytes)
            // On the ViewModel, not the screen: the cropper replaces the editor while it runs.
            viewModelScope.launch {
                val cropped = try {
                    bus.resultsFor(requestId).firstOrNull()
                } finally {
                    cropping = false
                }
                if (cropped != null) uploadOwnPhoto(cropped.bytes, audience, use, edit)
            }
            _events.tryEmit(ProfileCardEvent.NavigateToCropper(requestId))
        }
    }

    /** Called as the editor hands over to the cropper, so leaving the editor for it keeps the edit. */
    fun onCropperOpening() {
        cropping = true
    }

    private suspend fun uploadOwnPhoto(bytes: ByteArray, audience: CardAudience, use: OwnPhotoUse, edit: Int) {
        val photos = photos ?: return
        if (_uiState.value.isUploadingOwnPhoto) return
        _uiState.update { it.copy(isUploadingOwnPhoto = true) }
        var pending: CardOwnPhoto? = null
        try {
            // Finished even if the screen goes, so the finally below can delete what the server already stored.
            val uploaded = withContext(NonCancellable) { photos.upload(bytes, audience) }.also { pending = it }
            Logger.i(tag = TAG) { "card own photo uploaded for $audience: ${uploaded.fileId}" }
            val image = attempt("reading the card photo ${uploaded.fileId}") { photos.image(uploaded) }
            val state = _uiState.value
            if (!state.selectedAudience.isSameAs(audience) || state.isSavingDesign || edit != editGeneration) return
            editPhotos += uploaded
            recordStep()
            val withPhoto = state.overrides.copy(ownPhoto = uploaded)
            val used = when (use) {
                OwnPhotoUse.BACKGROUND -> withPhoto.withBackdrop(
                    CardBackgrounds.PHOTO,
                    CardBackdrop(source = CardBackgrounds.OWN, dim = state.overrides.backdrop?.dim ?: CardBackgrounds.DEFAULT_DIM),
                )
                OwnPhotoUse.BANNER -> withPhoto.with(CardOption.HEADER_SOURCE, CardHeaders.OWN, design = state.design)
            }.prunedAfter(state.overrides, state.design)
            _uiState.update {
                it.copy(
                    previewOverrides = used,
                    ownPhotoImages = if (image == null) it.ownPhotoImages else it.ownPhotoImages + (uploaded.fileId to image),
                )
            }
            pending = null
            render()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ownPhotoFailed("uploading the card photo for $audience", e)
        } finally {
            // Stored but never applied: the edit went away, or the screen did, while it uploaded.
            pending?.let(::discardOwnPhoto)
            _uiState.update { it.copy(isUploadingOwnPhoto = false) }
        }
    }

    /** Drops the photo and every use of it; a saved card keeps pointing at its file until the edit is saved. */
    fun onOwnPhotoRemoved() {
        val state = _uiState.value
        val photo = state.overrides.ownPhoto ?: return
        if (state.isSavingDesign || state.isUploadingOwnPhoto) return
        recordStep()
        val o = state.overrides
        _uiState.update {
            it.copy(
                previewOverrides = o.copy(
                    ownPhoto = null,
                    background = o.background.takeUnless { o.backdrop?.source == CardBackgrounds.OWN },
                    backdrop = o.backdrop.takeUnless { it?.source == CardBackgrounds.OWN },
                    header = o.header?.let { h -> if (h.source == CardHeaders.OWN) h.copy(source = CardHeaders.PHOTO) else h },
                ),
            )
        }
        render()
    }

    private fun ownPhotoFailed(what: String, e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "$what failed" }
        _events.tryEmit(ProfileCardEvent.OwnPhotoFailed(FailureKind.of(e), e.serverReason()))
    }

    // Kept until the edit ends, as an earlier step of it may point at any of them again; a saved card's goes once the card is saved without it.
    private val editPhotos = mutableSetOf<CardOwnPhoto>()

    // A save under way keeps them: it drops all but the one it stores once it lands.
    private fun dropUnsavedEditPhotos() {
        if (!_uiState.value.isSavingDesign) dropEditPhotos(kept = null)
    }

    private fun dropEditPhotos(kept: CardOwnPhoto?) {
        (editPhotos - setOfNotNull(kept)).forEach(::discardOwnPhoto)
        editPhotos.clear()
    }

    // A circle card can borrow the Public card's overrides, so a file another card still points at stays.
    private fun discardUnlessShared(photo: CardOwnPhoto, owner: CardAudience) {
        // Without the circles the circle cards are missing from the list, and one may still point at the photo.
        if (circlesRead && _uiState.value.cards.none { !it.audience.isSameAs(owner) && it.overrides.ownPhoto == photo }) discardOwnPhoto(photo)
    }

    private fun discardOwnPhoto(photo: CardOwnPhoto) {
        val photos = photos ?: return
        // Outlives the screen: an abandoned upload must not stay on the drive.
        ownPhotoCleanup.launch {
            attempt("deleting the card photo ${photo.fileId}") { photos.delete(photo) }?.let { Logger.i(tag = TAG) { "card own photo deleted: ${photo.fileId}" } }
        }
    }

    // A covered edit changes the card's ground, which the preview's edge fade can only follow once the page is probed.
    private fun editOverrides(covered: Boolean = false, step: String? = null, edit: (CardOverrides) -> CardOverrides) {
        val state = _uiState.value
        if (state.isSavingDesign) return
        _uiState.update { it.copy(shuffled = false, replacedBackdrop = null) }
        val spec = CardDesignSpecs.of(state.design) ?: return
        val edited = edit(state.overrides).prunedAfter(state.overrides, state.design)
        if (edited == state.overrides || spec.options.isEmpty()) return
        recordStep(step)
        _uiState.update { it.copy(previewOverrides = edited) }
        if (!covered) {
            renderOptionEdit()
            return
        }
        designSwitchJob?.cancel()
        designSwitchJob = viewModelScope.launch {
            coverOutgoingDesign()
            if (!renderOptionEdit()) _uiState.update { it.copy(isSwitchingDesign = false) }
        }
    }

    private data class DesignStep(val design: String?, val overrides: CardOverrides?)

    private val undoSteps = ArrayDeque<DesignStep>()
    private val redoSteps = ArrayDeque<DesignStep>()
    private var lastStep: Pair<String, TimeMark>? = null
    private var stepCount = 0
    private var replacementStep: Int? = null

    // A drag across the colour square is one step: edits of one kind in quick succession join the step before them.
    private fun recordStep(kind: String? = null) {
        val last = lastStep
        val now = TimeSource.Monotonic.markNow()
        lastStep = kind?.let { it to now }
        if (kind != null && last != null && last.first == kind && last.second.elapsedNow() < STEP_JOIN_WINDOW) return
        val state = _uiState.value
        undoSteps.addLast(DesignStep(state.previewDesign, state.previewOverrides))
        if (undoSteps.size > MAX_UNDO_STEPS) undoSteps.removeFirst()
        stepCount++
        expireReplacement()
        redoSteps.clear()
        publishSteps()
    }

    fun onUndo() = stepTo(undoSteps, redoSteps)

    fun onRedo() = stepTo(redoSteps, undoSteps)

    private fun stepTo(from: ArrayDeque<DesignStep>, to: ArrayDeque<DesignStep>) {
        val state = _uiState.value
        if (state.isSavingDesign) return
        val step = from.removeLastOrNull() ?: return
        to.addLast(DesignStep(state.previewDesign, state.previewOverrides))
        lastStep = null
        expireReplacement()
        publishSteps()
        // Fields are saved as they change, so a step brings back only the design.
        val overrides = step.overrides?.copy(fields = state.selectedCard?.overrides?.fields)
        if (state.copy(previewDesign = step.design).design != state.design) return showDesign(step.design, overrides)
        _uiState.update { it.copy(previewDesign = step.design, previewOverrides = overrides, shuffled = false, replacedBackdrop = null) }
        renderOptionEdit()
    }

    private fun clearSteps() {
        undoSteps.clear()
        redoSteps.clear()
        lastStep = null
        expireReplacement()
        publishSteps()
    }

    private fun expireReplacement() {
        replacementStep = null
    }

    private fun publishSteps() = _uiState.update { it.copy(canUndo = undoSteps.isNotEmpty(), canRedo = redoSteps.isNotEmpty()) }

    // An option edit leaves the card's data as it was, so the last payload is reused instead of rebuilt.
    private fun renderOptionEdit(): Boolean {
        val last = lastRendered
        val state = _uiState.value
        val overrides = effectiveOverrides(state.design, state.selectedAudience)
        // Another own photo needs its image resolved, which only a full render does.
        if (last == null || renderJob?.isActive == true || overrides.ownPhoto != last.overrides?.ownPhoto) {
            render()
            return true
        }
        val payload = last.copy(design = state.design, overrides = overrides.takeUnless { it.isEmpty() })
        if (payload == last) return false
        lastRendered = payload
        if (state.isExporting) renderDeferredByExport = true else _host.value?.render(payload)
        return true
    }

    private suspend fun coverOutgoingDesign() {
        val host = _host.value ?: return
        if (!_uiState.value.isCardReady) return
        val cover = attempt("capturing the outgoing design") { host.snapshot() } ?: return
        _designCover.value = cover
        _uiState.update { it.copy(isSwitchingDesign = true) }
        // The page paints a render in its next frame, which would show the new design before the cover is up.
        if (designCoverDrawn) withTimeoutOrNull(COVER_SHOWN_TIMEOUT) { shownDesignCover.first { it === cover } }
    }

    private var sheetOpenOnReturn = false
    private var editorShown = false
    private var savedInEditor = false

    fun onLeftForEditor() {
        sheetOpenOnReturn = true
    }

    // The card's arrival. Only an editor opened from the card returns to it, and the share sheet follows one whose save the server confirmed.
    fun takeSheetOpenOnReturn(): Boolean {
        val returning = sheetOpenOnReturn
        if (savedInEditor) onShareCardClicked()
        sheetOpenOnReturn = false
        savedInEditor = false
        return returning
    }

    fun onCardShown() {
        cardShown = true
    }

    fun onCardLeft() {
        cardShown = false
        sendEventsToApp()
        inAppShareJob?.cancel()
        onSharePanelClosed()
    }

    // The card takes its return before this runs: an editor left for anywhere else must not open the sheet later.
    fun onEditorLeft() {
        if (cropping) return
        editorShown = false
        savedInEditor = false
    }

    private fun onSavedInEditor() {
        if (editorShown && sheetOpenOnReturn) savedInEditor = true
    }

    fun onShareCardClicked() {
        _uiState.update { it.copy(isSharePanelOpen = true) }
    }

    fun onSharePanelClosed() {
        _uiState.update { it.copy(isSharePanelOpen = false, isSendPickerOpen = false) }
    }

    // A circle card deleted since it was sent falls back to the public card; false while the circles are unread.
    fun onSentCardOpened(circleId: String?): Boolean {
        val sent = circleId?.let { id -> _uiState.value.cards.firstOrNull { (it.audience as? CardAudience.Circle)?.id?.let { c -> compareStringUuId(c, id) } == true } }
        onCardOpened(sent?.audience ?: CardAudience.Public)
        return sent != null || circleId == null || circlesRead
    }

    fun onCardOpened(audience: CardAudience) {
        val state = _uiState.value
        val card = state.cards.firstOrNull { it.audience.isSameAs(audience) }
        if (state.isExporting || card == null) return
        selectAudience(card.audience)
    }

    private fun CardAudience.logName() = when (this) {
        CardAudience.Public -> "Public"
        is CardAudience.Circle -> label
    }

    suspend fun captureEditorTiles() {
        reloadJob?.join()
        capturingTiles = true
        try {
            captureTiles()
        } finally {
            capturingTiles = false
        }
    }

    private suspend fun captureTiles() {
        val host = _host.value ?: return
        // A tile captured before the posts land would be stored without them.
        storedTilesJob?.join()
        withTimeoutOrNull(INTRO_READY_TIMEOUT) { postsJob?.join() }
        val owner = content?.odinId?.domainName ?: return
        val stale = _uiState.value.cards.mapNotNull { card ->
            val key = audienceKey(card.audience)
            val design = if (card.audience == CardAudience.Public) _uiState.value.savedDesign else card.design
            val payload = payloadFor(design, card.audience) ?: return
            val hash = payloadHashes[key]?.takeIf { it.first == payload }?.second
                ?: payload.tileHash().also { payloadHashes[key] = payload to it }
            if (tileHashes[key] == hash && key in _introTiles.value) null else StaleTile(card, key, payload, hash)
        }
        if (stale.isEmpty()) return
        host.isLoaded.first { it }
        var touched = false
        host.sizeForTiles(true)
        host.scrollToTop()
        try {
            for ((card, key, payload, hash) in stale) {
                if (_uiState.value.isExporting) return
                val ready = withTimeoutOrNull(INTRO_READY_TIMEOUT) {
                    host.events.onSubscription { touched = true; host.render(payload) }.first { it is CardEvent.Ready }
                }
                if (ready == null) {
                    Logger.w(tag = TAG) { "card intro: no ready reply for ${card.audience.logName()}" }
                    _introTiles.update { it - key }
                    continue
                }
                withTimeoutOrNull(PAINT_TIMEOUT) {
                    host.events.onSubscription { host.requestPaint() }.first { it is CardEvent.Painted }
                }
                if (_uiState.value.isExporting) return
                val image = attempt("capturing the ${card.audience.logName()} intro tile") { host.snapshot() ?: exportedStill(host) }
                if (image == null) {
                    Logger.i(tag = TAG) { "card intro: no snapshot for ${card.audience.logName()}, tile stays a placeholder" }
                    // An outdated still would show what the card no longer does.
                    _introTiles.update { tiles -> tiles - stale.dropWhile { it.key != key }.map { it.key }.toSet() }
                    return
                }
                if (_uiState.value.isExporting) return
                tileHashes[key] = hash
                _introTiles.update { it + (key to image) }
                viewModelScope.launch { attempt("storing the ${card.audience.logName()} tile") { source.storeTile(owner, key, hash, image) } }
            }
        } finally {
            host.sizeForTiles(false)
            if (touched) lastRendered?.let(host::render)
        }
    }

    // Desktop and web have no native snapshot, so the page draws the still itself: what it shows when narrow, else its compact card at 390x844.
    @OptIn(ExperimentalResourceApi::class)
    private suspend fun exportedStill(host: CardHost): ImageBitmap? {
        val png = withTimeoutOrNull(EXPORT_TIMEOUT) {
            host.events.onSubscription { host.exportPng() }.first { it is CardEvent.Png || it is CardEvent.Error }
        } as? CardEvent.Png ?: return null
        return withContext(Dispatchers.Default) { decodeCardPng(png.base64)?.decodeToImageBitmap() }
    }

    private fun selectAudience(audience: CardAudience) {
        val state = _uiState.value
        if (audience == state.selectedAudience || state.cards.none { it.audience == audience }) return
        dropUndo()
        designSwitchJob?.cancel()
        _cover.value = null
        dropUnsavedEditPhotos()
        clearSteps()
        _uiState.update { it.copy(selectedAudience = audience, previewDesign = null, previewOverrides = null, shuffled = false, replacedBackdrop = null) }
        designSwitchJob = viewModelScope.launch {
            if (!_uiState.value.isExporting) coverOutgoingDesign()
            // One webview shows every card, so the next one would open at the previous one's scroll.
            _host.value?.scrollToTop()
            render()
        }
    }

    fun onFieldShown(id: Uuid, shown: Boolean) {
        val state = _uiState.value
        val item = state.contentItems.firstOrNull { it.id == id } ?: return
        if (item.required) return
        val known = state.attributes.mapTo(mutableSetOf()) { it.id.toString() }
        editFields { it.withHidden(id.toString(), hidden = !shown, known = known) }
    }

    fun onSectionShown(kind: String, shown: Boolean) = editFields { it.withSectionHidden(kind, hidden = !shown) }

    fun onFieldsReordered(ids: List<Uuid>) {
        val known = _uiState.value.attributes.filter { isOrderableType(it.type) }.mapTo(mutableSetOf()) { it.id.toString() }
        editFields { it.withOrder(ids.map(Uuid::toString), known) }
    }

    // Saved at once, like a content change: it belongs to the card, not to the design being tried out.
    private fun editFields(edit: (CardFields?) -> CardFields?) {
        if (!refusedForPermission()) applyFields(edit)
    }

    private fun applyFields(edit: (CardFields?) -> CardFields?) {
        val state = _uiState.value
        val card = state.selectedCard ?: return
        if (state.isCircleReadOnly || state.isCardBusy) return
        val fields = edit(card.overrides.fields)
        if (fields == card.overrides.fields) return
        val audience = card.audience
        _uiState.update {
            it.copy(
                cards = if (audience == CardAudience.Public) it.cards.withPublicSaved(card.design, card.overrides.copy(fields = fields))
                else it.cards.map { c -> if (c.audience == audience) c.copy(overrides = c.overrides.copy(fields = fields)) else c },
                previewOverrides = it.previewOverrides?.copy(fields = fields),
            )
        }
        audienceKey(audience).let { fieldsEdited[it] = (fieldsEdited[it] ?: 0) + 1 }
        render()
        viewModelScope.launch { fieldsLock.withLock { writeFields(audience) } }
    }

    private suspend fun writeFields(audience: CardAudience) {
        if (audience is CardAudience.Circle) persistTemplateIfUnsaved(audience)
        val card = _uiState.value.cards.firstOrNull { it.audience == audience } ?: return
        val key = audienceKey(audience)
        val edit = fieldsEdited[key] ?: 0
        var refused = false
        val stored = attempt("saving the fields of the ${audience.logName()} card", onFailure = { refused = it.isRecoverablePermissionFailure() }) {
            when (audience) {
                CardAudience.Public -> source.savePublicCard(card.design, card.overrides, storedCards()) ?: card
                is CardAudience.Circle -> source.saveCircleCard(card)
            }
        }
        if (stored == null) {
            _events.tryEmit(if (audience is CardAudience.Circle && !source.supportsCircleCards) ProfileCardEvent.CircleCardsUnsupported else ProfileCardEvent.DesignSaveFailed)
            // A refusal keeps the edit while the check runs: Missing asks and a grant writes it, any other answer undoes it.
            if (refused && permission != null) {
                refusedFields += audience
                val check = permission.recheckPermissions()
                viewModelScope.launch {
                    check.join()
                    permission.awaitVerdict()
                    if (!permission.permissionsChecked.value || permission.permissionsGranted.value) dropRefusedWrites()
                }
            } else {
                fieldsWritten[key] = maxOf(fieldsWritten[key] ?: 0, edit)
                load(force = true)
            }
            return
        }
        fieldsWritten[key] = maxOf(fieldsWritten[key] ?: 0, edit)
        keepWritten(stored)
        onSavedInEditor()
    }

    fun onContentAudienceChosen(id: Uuid, audience: ProfileAudience) {
        val state = _uiState.value
        if (state.isContentBusy || !audience.isSavableWith(state.circles)) return
        val item = state.contentItems.firstOrNull { it.id == id }?.takeUnless { it.required } ?: return
        val attribute = state.attributes.firstOrNull { it.id == id } ?: return
        if (audience == attribute.audience(state.circles)) return
        val card = state.selectedAudience
        val removal = card is CardAudience.Circle && item.shown && !card.shows(audience)
        requestWrite(ContentWrite(attribute.type, attribute.data, audience, attribute, item.text, announce = true, removal = removal))
    }

    fun onPublicConfirmed() {
        val pending = _uiState.value.pendingPublic ?: return
        _uiState.update { it.copy(pendingPublic = null) }
        if (_uiState.value.isContentBusy) return
        writeContent(pending)
    }

    fun onPublicCancelled() = _uiState.update { it.copy(pendingPublic = null) }

    fun onNamelessConfirmed() {
        val pending = _uiState.value.pendingNameless ?: return
        _uiState.update { it.copy(pendingNameless = null) }
        if (_uiState.value.isContentBusy) return
        writeContent(pending)
    }

    fun onNamelessCancelled() = _uiState.update { it.copy(pendingNameless = null) }

    private fun requestWrite(write: ContentWrite) {
        val wasPublic = write.existing?.audience(_uiState.value.circles) == ProfileAudience.Public
        if (write.audience == ProfileAudience.Public && !wasPublic) {
            _uiState.update { it.copy(pendingPublic = write) }
            return
        }
        if (wasPublic && write.audience != ProfileAudience.Public && write.type == ProfileAttributeTypes.NAME) {
            _uiState.update { it.copy(pendingNameless = write) }
            return
        }
        writeContent(write)
    }

    fun onContentAdded(type: String, updates: Map<String, String>, thumb: LinkThumbEdit? = null) {
        val state = _uiState.value
        if (state.isContentBusy) return
        // A repeatable type only refills a blank record; one with a value stays and the add is a new record.
        val existing = LoadedProfileAttributes.from(state.attributes).byType[type]
            ?.takeUnless { type in REPEATABLE_TYPES && state.contentItems.any { item -> item.id == it.id } }
        val existingAudience = existing?.audience(state.circles)
        val audience = existingAudience?.let { it.shownOn(state.selectedAudience, true, null) ?: it } ?: state.selectedAudience.newItemAudience()
        val edit = computeAttributeEdit(existing, type, updates, audience, existingAudience) ?: return
        requestWrite(ContentWrite(edit.type, edit.data, edit.audience, existing, labelOf(state, existing?.id, updates), thumb = thumb))
    }

    fun onCardSelected(audience: CardAudience) = selectAudience(audience)

    fun onDeleteCircleConfirmed() {
        val state = _uiState.value
        val circle = state.deletableCircle ?: return
        if (state.isDeletingCircle) return
        _uiState.update { it.copy(isDeletingCircle = true) }
        viewModelScope.launch {
            val deleted = attempt("deleting circle") { source.deleteCircle(circle.id, removeMembers = circle.memberCount > 0) } != null
            _uiState.update { it.copy(isDeletingCircle = false) }
            if (deleted) {
                state.savedOverrides.ownPhoto?.let { discardUnlessShared(it, state.selectedAudience) }
                selectAudience(CardAudience.Public)
                load(force = true)
            } else {
                _events.tryEmit(ProfileCardEvent.CircleDeleteFailed)
            }
        }
    }

    // The editor can open long after the card was loaded, and the profile may have changed since.
    fun onContentEditorShown() {
        editorShown = true
        load()
        // Checked before writing: a grant older than Contacts' permission list refuses every profile write.
        permission?.takeIf { !it.permissionsGranted.value && it.uiState.value == ExtendPermissionUiState.Idle }?.recheckPermissions()
    }

    fun onContentEdited(id: Uuid, updates: Map<String, String>, audience: ProfileAudience, thumb: LinkThumbEdit? = null) {
        val state = _uiState.value
        if (state.isContentBusy || !audience.isSavableWith(state.circles)) return
        val attribute = state.attributes.firstOrNull { it.id == id } ?: return
        val edit = computeAttributeEdit(attribute, attribute.type, updates, audience, attribute.audience(state.circles))
            ?: AttributeEdit(attribute.type, attribute.data, audience).takeIf { thumb != null }
            ?: return
        requestWrite(ContentWrite(edit.type, edit.data, edit.audience, attribute, labelOf(state, id, updates), thumb = thumb))
    }

    fun onLinkFeatured(id: Uuid, featured: Boolean) = editFields { it.withFeatured(id.toString(), featured) }

    private fun labelOf(state: ProfileCardUiState, id: Uuid?, updates: Map<String, String>): String =
        updates.filterKeys { it != ProfileAttributeTypes.KEY_LINK_STYLE && it != ProfileAttributeTypes.KEY_LINK_ICON }.values.filter { it.isNotBlank() }.joinToString(", ").ifBlank { state.contentItems.firstOrNull { it.id == id }?.text.orEmpty() }

    fun onContentDeleted(id: Uuid) {
        val state = _uiState.value
        if (state.isContentBusy || refusedForPermission()) return
        val attribute = state.attributes.firstOrNull { it.id == id } ?: return
        dropUndo()
        _uiState.update { it.copy(isContentBusy = true) }
        viewModelScope.launch {
            val deleted = attempt("deleting profile content ${attribute.type}") { source.deleteProfileAttribute(attribute) } == true
            if (deleted) {
                CardLinkLook.thumbOf(attribute.data)?.let(::discardLinkThumb)
                applyAttributes(emptyList(), saved = true, removed = setOf(id))
            } else {
                contentSaveFailed()
            }
        }
    }

    private fun dropUndo() {
        if (audienceUndo == null) return
        audienceUndo = null
        _events.tryEmit(ProfileCardEvent.ImportUndoExpired)
    }

    private fun writeContent(write: ContentWrite) {
        if (refusedForPermission()) return
        val (type, data, audience, existing, itemLabel, announce, removal) = write
        dropUndo()
        val card = _uiState.value.selectedAudience
        _uiState.update { it.copy(isContentBusy = true) }
        viewModelScope.launch {
            persistTemplateIfUnsaved(card)
            val kept = existingCircles(audience.circleIds)
            val target = audience.keepingOtherCircles(kept)
            val before = existing?.data?.let(CardLinkLook::thumbOf)
            val after = if (type == ProfileAttributeTypes.LINK) linkThumbFor(write, target.toAcl()) ?: return@launch else null
            val toSave = if (after == null) data else CardLinkLook.withThumb(data, after.thumb)
            val saved = writingThumb("saving profile content $type", before, after?.thumb, replaced = after != null && after.thumb != before) {
                source.saveProfileAttribute(type, toSave, target, existing)
            }
            if (saved == null) {
                contentSaveFailed()
                return@launch
            }
            applyAttributes(listOf(saved), saved = true, removed = deleteDuplicates(existing))
            if (removal) {
                audienceUndo = existing
                _events.tryEmit(ProfileCardEvent.ContentRemovedFromCard)
                return@launch
            }
            val movedAcrossPublic = existing != null && (audience == ProfileAudience.Public) != (existing.audience(circles) == ProfileAudience.Public)
            if (announce && movedAcrossPublic) {
                audienceUndo = existing
                _events.tryEmit(ProfileCardEvent.AudienceChanged(itemLabel, nowPublic = audience == ProfileAudience.Public))
            }
        }
    }

    fun onAudienceUndone() {
        val previous = audienceUndo ?: return
        if (_uiState.value.isContentBusy) return
        audienceUndo = null
        _uiState.update { it.copy(isContentBusy = true) }
        viewModelScope.launch {
            val current = _uiState.value.attributes.firstOrNull { it.id == previous.id }
            if (current == null) {
                applyAttributes(emptyList(), saved = false)
                return@launch
            }
            val kept = existingCircles(previous.acl.circleIdList.orEmpty())
            val restored = restoreAcls(listOf(previous to current), kept)
            if (restored.failed.isNotEmpty()) _events.tryEmit(ProfileCardEvent.ContentSaveFailed)
            applyAttributes(restored.attributes, saved = restored.failed.isEmpty(), failed = restored.failed.isNotEmpty())
        }
    }

    // A same-data leftover would keep showing the item to every connection after it was hidden.
    private suspend fun deleteDuplicates(edited: ProfileAttribute?): Set<Uuid> {
        if (edited == null || edited.type in REPEATABLE_TYPES) return emptySet()
        val loaded = LoadedProfileAttributes.from(_uiState.value.attributes)
        if (loaded.byType[edited.type]?.id != edited.id) return emptySet()
        return loaded.duplicates[edited.type].orEmpty()
            .filter { attempt("deleting a leftover ${it.type}") { source.deleteProfileAttribute(it) } == true }
            .map { it.id }
            .toSet()
    }

    // The web resolves a Public template itself but can't tell which circle a visitor is in, so a circle card is stored on its first edit or send.
    private suspend fun persistTemplateIfUnsaved(audience: CardAudience, onFailure: (Exception) -> Unit = {}): Boolean = templateLock.withLock {
        val card = _uiState.value.cards.firstOrNull { it.audience.isSameAs(audience) }
        if (card == null || card.audience !is CardAudience.Circle || !card.isDefault || cardTemplateFor(card.audience) == null || !source.supportsCircleCards) return@withLock false
        val stored = attempt("saving the ${card.audience.logName()} card template", onFailure) { source.saveCircleCard(card) }
        _uiState.update(::withCircleSupport)
        if (stored == null) return@withLock false
        cardSaves++
        _uiState.update { state -> state.copy(cards = state.cards.map { if (it.audience.isSameAs(stored.audience)) stored else it }) }
        true
    }

    fun onPhotoChanged() = load(force = true)

    /** Reloads so the new circle's card exists, then lands on it and saves it with only the photo and name showing. */
    fun onCircleCreated(id: String) {
        viewModelScope.launch {
            load(force = true)
            loadJob?.join()
            val listed = _uiState.value.cards.firstOrNull { it.audience.isSameAs(CardAudience.Circle(id, "")) }
                ?: return@launch
            // Unsaved, it borrows the public card; a card created here starts from the plain default instead.
            if (listed.isDefault && source.supportsCircleCards) {
                val fields = listed.overrides.fields.startingBlank(_uiState.value.let { cardContentItems(it.attributes, it.circles, listed.audience, listed.overrides.fields) })
                val fresh = listed.copy(design = NEW_CARD_TEMPLATE.design, overrides = NEW_CARD_TEMPLATE.overrides.copy(fields = fields))
                _uiState.update { s -> s.copy(cards = s.cards.map { if (it.audience == listed.audience) fresh else it }) }
                selectAudience(fresh.audience)
                fieldsLock.withLock { writeFields(fresh.audience) }
                return@launch
            }
            selectAudience(listed.audience)
            if (listed.isDefault && !_uiState.value.isCircleReadOnly) applyFields { it.startingBlank(_uiState.value.contentItems) }
        }
    }

    // A deleted circle stays named in stored ACLs and the server refuses any write that names it; ids the server can't confirm are kept.
    private suspend fun existingCircles(ids: List<String>): (String) -> Boolean {
        fun known(id: String) = circles.any { compareStringUuId(it.id, id) }
        if (ids.all(::known)) return { true }
        val onServer = attempt("listing the server's circles") { source.serverCircleIds() } ?: return { true }
        return { id -> known(id) || onServer.any { compareStringUuId(it, id) } }
    }

    private class Restored(val attributes: List<ProfileAttribute>, val failed: List<ProfileAttribute>)

    private class ThumbChoice(val thumb: CardOwnPhoto?)

    // A new image that fails keeps the stored one, so the rest of the edit saves.
    private suspend fun linkThumbFor(write: ContentWrite, acl: AccessControlList): ThumbChoice? {
        val existing = write.existing
        val current = existing?.let { CardLinkLook.thumbOf(it.data) }
        val photos = photos ?: return ThumbChoice(current)
        if (write.thumb == LinkThumbEdit.Removed) return ThumbChoice(null)
        var failure: Exception? = null
        val uploaded = attempt("preparing the thumbnail of a link", onFailure = { failure = it }) {
            when (val edit = write.thumb) {
                is LinkThumbEdit.Picked -> edit.read()
                LinkThumbEdit.FromPage -> write.data.strictString(ProfileAttributeTypes.KEY_LINK_TARGET)?.let { source.pageImage(it) }
                    ?: run { _events.tryEmit(ProfileCardEvent.LinkPageImageMissing); null }
                LinkThumbEdit.Removed, null -> null
            }?.let { bytes -> withContext(NonCancellable) { photos.uploadLinkThumb(bytes, acl) } }
        }
        if (uploaded != null) return ThumbChoice(uploaded)
        failure?.let { e ->
            val event = ProfileCardEvent.LinkImageFailed(FailureKind.of(e), e.serverReason())
            // With only the image changed, saving would report an edit that didn't happen.
            if (existing != null && write.data == existing.data && acl == existing.acl) return null.also { contentSaveFailed(event) }
            _events.tryEmit(event)
        }
        // The stored image can't stay with readers its link no longer has, so a failed copy stops the write.
        return attempt(
            "copying the thumbnail of a link to its new readers",
            onFailure = { contentSaveFailed(ProfileCardEvent.LinkImageFailed(FailureKind.of(it), it.serverReason())) },
        ) { ThumbChoice(if (existing == null || current == null) null else thumbUnder(current, existing.acl, acl)) }
    }

    // The thumbnail carries its link's ACL, so a link that changes readers gets a copy under theirs; null when the old file is gone.
    private suspend fun thumbUnder(thumb: CardOwnPhoto, from: AccessControlList, to: AccessControlList): CardOwnPhoto? {
        val photos = photos ?: return thumb
        if (!linkThumbAccessChanged(from, to)) return thumb
        val bytes = photos.bytes(thumb) ?: return null
        return withContext(NonCancellable) { photos.uploadLinkThumb(bytes, to) }
    }

    // Deletes the image the write left unused; a cancel or an unanswered write may have stored the new one, so both stay.
    private suspend fun <T> writingThumb(what: String, before: CardOwnPhoto?, new: CardOwnPhoto?, replaced: Boolean, write: suspend () -> T): T? {
        if (!replaced) return attempt(what, block = write)
        if (!currentCoroutineContext().isActive) {
            new?.let(::discardLinkThumb)
            throw CancellationException("cancelled before $what")
        }
        var refused = false
        val written = attempt(what, onFailure = { refused = it.serverAnswer()?.status in 400..499 }, block = write)
        (if (written != null) before else new?.takeIf { refused })?.let(::discardLinkThumb)
        return written
    }

    private fun discardLinkThumb(thumb: CardOwnPhoto) {
        val photos = photos ?: return
        ownPhotoCleanup.launch {
            // A public thumbnail that outlives its link stays readable by anyone, so a failed delete is retried.
            val retries = THUMB_DELETE_RETRIES.iterator()
            while (attempt("deleting the link thumbnail ${thumb.fileId}") { photos.delete(thumb) } == null) {
                if (!retries.hasNext()) {
                    Logger.e(tag = TAG) { "link thumbnail ${thumb.fileId} could not be deleted and stays on the drive" }
                    return@launch
                }
                delay(retries.next())
            }
        }
    }

    // A restore that fails keeps the attribute as the server has it, so the list never shows an access that was not written.
    private suspend fun restoreAcls(pairs: List<Pair<ProfileAttribute, ProfileAttribute>>, kept: (String) -> Boolean): Restored {
        val failed = mutableListOf<ProfileAttribute>()
        val attributes = pairs.map { (previous, current) ->
            val restoring = previous.keepingCircles(kept)
            val before = CardLinkLook.thumbOf(current.data)
            val after = if (before == null) null else {
                attempt("copying the thumbnail of link ${current.id}") { ThumbChoice(thumbUnder(before, current.acl, restoring.acl)) }
                    ?: return@map current.also { failed += previous }
            }
            val replaced = after != null && after.thumb != before
            val written = if (replaced) current.copy(data = CardLinkLook.withThumb(current.data, after.thumb)) else current
            val restored = writingThumb("restoring the access of ${previous.type}", before, after?.thumb, replaced) {
                source.restoreProfileAttribute(written, restoring)
            }
            if (restored == null) failed += previous
            restored ?: current
        }
        return Restored(attributes, failed)
    }

    private fun applyAttributes(changed: List<ProfileAttribute>, saved: Boolean, removed: Set<Uuid> = emptySet(), failed: Boolean = false) {
        val ids = changed.map { it.id }.toSet() + removed
        content = content?.let { c -> c.copy(attributes = c.attributes.filterNot { it.id in ids } + changed) }
        if (saved) onSavedInEditor()
        _uiState.update {
            it.copy(
                isContentBusy = false,
                contentSaves = if (saved) it.contentSaves + 1 else it.contentSaves,
                contentFailures = if (failed) it.contentFailures + 1 else it.contentFailures,
                attributes = it.attributes.filterNot { a -> a.id in ids } + changed,
            )
        }
        render()
    }

    private fun contentSaveFailed(event: ProfileCardEvent = ProfileCardEvent.ContentSaveFailed) {
        _uiState.update { it.copy(isContentBusy = false, contentFailures = it.contentFailures + 1) }
        _events.tryEmit(event)
    }

    fun onPreviewDiscarded() {
        // Opening the cropper takes the editor off screen, which must not throw the edit away.
        if (cropping) return
        editGeneration++
        dropUnsavedEditPhotos()
        clearSteps()
        if (_uiState.value.previewDesign == null && _uiState.value.previewOverrides == null) return
        _uiState.update { it.copy(previewDesign = null, previewOverrides = null, shuffled = false, replacedBackdrop = null) }
        render()
    }

    private fun dropRefusedWrites() {
        if (refusedFields.isEmpty()) return
        for (audience in refusedFields) {
            val key = audienceKey(audience)
            fieldsWritten[key] = fieldsEdited[key] ?: 0
        }
        refusedFields.clear()
        load(force = true)
    }

    private fun retryRefusedWrites() {
        val audiences = refusedFields.toList()
        refusedFields.clear()
        if (audiences.isNotEmpty()) viewModelScope.launch { fieldsLock.withLock { audiences.forEach { writeFields(it) } } }
    }

    private fun refusedForPermission(): Boolean {
        val permission = permission ?: return false
        if (!permission.permissionsChecked.value || permission.permissionsGranted.value) return false
        permission.recheckPermissions()
        _events.tryEmit(ProfileCardEvent.NeedsPermission)
        return true
    }

    fun onSaveDesign() {
        val state = _uiState.value
        if (!state.canSaveDesign || refusedForPermission()) return
        if (state.isCircleSelected) return saveCircleCard(state)
        val design = state.design
        val overrides = state.overrides.takeIf { state.previewOverrides != null }
        val edit = editGeneration
        _uiState.update { it.copy(isSavingDesign = true) }
        viewModelScope.launch {
            var refused = false
            val saved = attempt("saving the public card $design", onFailure = { refused = it.isRecoverablePermissionFailure() }) {
                val card = source.savePublicCard(design, overrides, storedCards())
                // Null is a server without the card type, where the local design is the only copy.
                if (card == null) {
                    source.saveDesign(design)
                    cardSaves++
                } else {
                    cardSaves++
                    keepWritten(card)
                    attempt("keeping the card design $design locally") { source.saveDesign(design) }
                    Unit
                }
            } != null
            if (!saved) {
                // The edit was left while this ran, which kept its uploads for the save.
                if (edit != editGeneration) dropEditPhotos(kept = null)
                _uiState.update { it.copy(isSavingDesign = false) }
                if (refused && permission != null) {
                    permission.recheckPermissions()
                    _events.tryEmit(ProfileCardEvent.NeedsPermission)
                } else {
                    _events.tryEmit(ProfileCardEvent.DesignSaveFailed)
                }
                return@launch
            }
            dropEditPhotos(kept = state.overrides.ownPhoto)
            _uiState.update {
                val newerPick = it.previewDesign?.takeIf { p -> p != design }
                it.copy(
                    isSavingDesign = false,
                    savedDesign = design,
                    hasLocalPublicDesign = true,
                    previewDesign = newerPick,
                    previewOverrides = it.previewOverrides.takeIf { newerPick != null },
                    cards = it.cards.withPublicSaved(design, overrides),
                )
            }
            state.savedOverrides.ownPhoto?.takeIf { it != state.overrides.ownPhoto }?.let { discardUnlessShared(it, CardAudience.Public) }
            clearSteps()
            render()
            onSavedInEditor()
            _events.tryEmit(ProfileCardEvent.DesignSaved)
        }
    }

    private fun saveCircleCard(state: ProfileCardUiState) {
        val card = state.selectedCard ?: return
        val overrides = state.overrides.takeIf { state.previewOverrides != null }
        val updated = card.withDesign(state.design, overrides)
        val edit = editGeneration
        _uiState.update { it.copy(isSavingDesign = true) }
        viewModelScope.launch {
            val stored = attempt("saving the ${card.audience} card") { source.saveCircleCard(updated) }
            if (stored == null && edit != editGeneration) dropEditPhotos(kept = null)
            _uiState.update {
                val newerPick = it.previewDesign?.takeIf { p -> p != updated.design }
                withCircleSupport(
                    if (stored != null) it.copy(
                        isSavingDesign = false,
                        previewDesign = newerPick,
                        previewOverrides = it.previewOverrides.takeIf { newerPick != null },
                        cards = it.cards.map { c -> if (c.audience == updated.audience) stored else c },
                    )
                    else it.copy(isSavingDesign = false),
                )
            }
            if (stored != null) {
                card.overrides.ownPhoto?.takeIf { it != stored.overrides.ownPhoto }?.let { discardUnlessShared(it, card.audience) }
                dropEditPhotos(kept = stored.overrides.ownPhoto)
                clearSteps()
                render()
                onSavedInEditor()
            }
            val event = when {
                stored != null -> ProfileCardEvent.DesignSaved
                !source.supportsCircleCards -> ProfileCardEvent.CircleCardsUnsupported
                else -> ProfileCardEvent.DesignSaveFailed
            }
            _events.tryEmit(event)
        }
    }

    private fun withCircleSupport(state: ProfileCardUiState) = state.copy(circleCardsSupported = source.supportsCircleCards)

    // On the editor's resume: a stale page reloads under a still of the card, which lifts once the reloaded card paints.
    fun onEditorResumed() {
        val host = _host.value ?: return
        if (!host.isPageStale() || capturingTiles || reloadJob?.isActive == true || _uiState.value.isExporting) return
        reloadJob = viewModelScope.launch {
            val before = _designCover.value
            coverOutgoingDesign()
            // Desktop and web take no still; an earlier design switch's still must not stand in for this card.
            if (_designCover.value === before) _designCover.value = null
            if (_host.value !== host || !host.isLoaded.value) return@launch liftReloadCover()
            reloadingPage = true
            host.reload()
            // Tile capture waits on this job, so it must not end before the reloaded page answers its first render.
            withTimeoutOrNull(CARD_LOADED_TIMEOUT) { host.isLoaded.first { it }; readyCount.first { it > 0 } } ?: liftReloadCover()
        }
    }

    private fun liftReloadCover() {
        reloadingPage = false
        _designCover.value = null
        _uiState.update { it.copy(isSwitchingDesign = false) }
    }

    fun onEditorClosed() {
        dropUndo()
    }

    /** Picks up profile edits made since the pre-warm; the warm card shows until they land. */
    fun onScreenShown() {
        startHost()
        retryFailures()
        // The pre-warm's posts serve the first showing; a later one picks up newly published posts.
        if (shownBefore) postsFresh = false
        shownBefore = true
        load()
    }

    fun onRetry() {
        retryFailures()
        load()
    }

    private fun retryFailures() {
        failedImages.forEach(imageSrcs::remove)
        failedImages.clear()
        if (!_uiState.value.cardFailed) return
        _uiState.update { it.copy(cardFailed = false) }
        val host = _host.value ?: return
        // A page that never loaded only queues a render; the host sends the last one itself once a reload succeeds.
        if (host.isLoaded.value) lastRendered?.let(host::render) else host.reload()
    }

    // A picture shared outside the chat is of the public card, so a selected circle card is swapped out for it.
    fun onShareClicked() {
        exportCard(swapToPublic = _uiState.value.isCircleSelected) { bytes ->
            val path = attempt("writing the card image") { source.writeShareImage(bytes) }
            _events.tryEmit(if (path == null) ProfileCardEvent.ShareFailed else ProfileCardEvent.ShareImage(path, cardFileName()))
        }
    }

    val inAppDestinations: List<ShareDestination> get() = source.inAppDestinations

    private var inAppShareJob: Job? = null

    // Cancelled if the card is left first: the composer must not open over another screen.
    fun onShareInApp(destination: ShareDestination) {
        inAppShareJob = exportCard(swapToPublic = _uiState.value.isCircleSelected) { bytes ->
            val link = _uiState.value.cardLink.orEmpty()
            val opened = attempt("opening $destination with the card") { source.openInApp(destination, bytes, cardFileName(), link) }
            if (opened != true) _events.tryEmit(ProfileCardEvent.ShareFailed)
        }
    }

    private fun cardFileName() = content?.odinId?.domainName?.let { "$it-card.png" } ?: "card.png"

    fun cardRecipients(circleId: String?): Flow<CardRecipients?> {
        val none = flowOf(CardRecipients.Listed(emptyList()))
        val self = content?.odinId?.domainName ?: return none
        return cardSender?.recipients(circleId, self) ?: none
    }

    fun onSendInChatClicked() {
        _uiState.update { it.copy(isSharePanelOpen = false, isSendPickerOpen = true) }
    }

    // A send under way carries on: its outcome is reported on the card.
    fun onSendPickerClosed() {
        _uiState.update { it.copy(isSendPickerOpen = false) }
    }

    // The selected card itself, a circle card included: that is the card its recipients are meant to see.
    fun onSendInChat(recipients: List<RecipientModel>) {
        val sender = cardSender ?: return
        val pictured = _uiState.value.selectedCard ?: return reportSend(CardSendEvent.Failed)
        var handedOver = false
        exportCard(
            swapToPublic = false,
            failed = { reportSend(CardSendEvent.Failed) },
            // The card says why it failed only while it shows.
            cardError = { if (cardShown) onSendPickerClosed() else reportSend(CardSendEvent.Failed) },
        ) deliver@{ bytes ->
            val card = storedForSending(pictured) ?: return@deliver reportSend(CardSendEvent.Failed)
            handedOver = true
            // Waited on so the picker stays busy; the report comes from the app's scope either way.
            val reported = CompletableDeferred<Unit>()
            sender.send(recipients, bytes, card) { outcome ->
                reportSend(if (outcome.sent == 0) CardSendEvent.Failed else CardSendEvent.Sent(outcome.sent, outcome.failed))
                reported.complete(Unit)
            }
            reported.await()
        }?.invokeOnCompletion { if (it is CancellationException && !handedOver) reportSend(CardSendEvent.Failed) }
    }

    /** Null when the card can't be stored: its recipients would open another one. */
    private suspend fun storedForSending(pictured: ProfileCard): ProfileCardDescriptor? = fieldsLock.withLock {
        val audience = pictured.audience
        persistTemplateIfUnsaved(audience, onFailure = { if (it.isRecoverablePermissionFailure()) permission?.recheckPermissions() })
        val cards = _uiState.value.cards
        val card = cards.firstOrNull { it.audience.isSameAs(audience) } ?: return null
        val id = when {
            !card.isDefault || audience !is CardAudience.Circle -> card.id
            cardTemplateFor(audience) != null -> if (source.supportsCircleCards) return null else null
            // Without a template it borrows the public card until it is edited.
            else -> cards.publicCard()?.takeIf { it.design == pictured.design && it.overrides == pictured.overrides }?.id ?: return null
        }
        ProfileCardDescriptor(circleId = (audience as? CardAudience.Circle)?.id, cardId = id?.toString())
    }

    // Closed even after a partial failure, as sending again would repeat the card; a cleared channel refuses trySend, so the app takes it.
    private fun reportSend(event: CardSendEvent) {
        _uiState.update { it.copy(isSendPickerOpen = false) }
        if (!cardShown) OutlivedCardSends.offer(event) else _sendEvents.trySend(event).onFailure { OutlivedCardSends.offer(event) }
        // The card may have been left between the check and the send; both drains take each event once.
        if (!cardShown) sendEventsToApp()
    }

    private fun sendEventsToApp() = generateSequence { _sendEvents.tryReceive().getOrNull() }.forEach(OutlivedCardSends::offer)

    private fun exportCard(
        swapToPublic: Boolean,
        failed: () -> Unit = { _events.tryEmit(ProfileCardEvent.ShareFailed) },
        cardError: () -> Unit = {},
        deliver: suspend (ByteArray) -> Unit,
    ): Job? {
        val host = _host.value
        if (!_uiState.value.canShare || host == null) return null
        _uiState.update { it.copy(isExporting = true) }
        return viewModelScope.launch {
            val publicPayload = if (swapToPublic) payloadFor(_uiState.value.savedDesign, CardAudience.Public) else null
            try {
                val result = withTimeoutOrNull(EXPORT_TIMEOUT) {
                    if (publicPayload != null) {
                        host.events.onSubscription { host.render(publicPayload) }.first { it is CardEvent.Ready }
                    }
                    host.events
                        .onSubscription { host.exportPng() }
                        .first { it is CardEvent.Png || it is CardEvent.Error }
                }
                when (result) {
                    is CardEvent.Png -> {
                        val bytes = withContext(Dispatchers.Default) { decodeCardPng(result.base64) }
                        if (bytes == null) {
                            Logger.w(tag = TAG) { "card export is not a PNG: ${result.base64.length} base64 chars, ${result.width}x${result.height}" }
                            failed()
                        } else {
                            deliver(bytes)
                        }
                    }
                    null -> {
                        Logger.w(tag = TAG) { "card export timed out after $EXPORT_TIMEOUT" }
                        failed()
                    }
                    // observeHost already reported it, and the full-height picker would cover its snackbar.
                    else -> cardError()
                }
            } finally {
                _uiState.update { it.copy(isExporting = false) }
                if (publicPayload != null || renderDeferredByExport) lastRendered?.let(host::render)
                renderDeferredByExport = false
            }
        }
    }

    override fun onCleared() {
        _host.value?.dispose()
        _sendEvents.cancel()
    }

    private fun observeHost(host: CardHost) {
        viewModelScope.launch {
            host.events.collect { event ->
                when (event) {
                    is CardEvent.Ready -> {
                        _uiState.update { it.copy(isCardReady = true, cardFailed = false, cardUnsupported = false) }
                        readyCount.update { it + 1 }
                    }
                    is CardEvent.Edges -> onEdges(event)
                    is CardEvent.Link -> openLink(event.href)
                    is CardEvent.Error -> onCardError(event)
                    CardEvent.Loaded, is CardEvent.Png, CardEvent.Painted -> Unit
                }
            }
        }
        viewModelScope.launch {
            host.isLoaded.collect { loaded ->
                if (!loaded && reloadingPage) {
                    reloadingPage = false
                    _uiState.update { it.copy(isCardReady = false) }
                    readyCount.value = 0
                } else if (!loaded) {
                    _designCover.value = null
                    _uiState.update { it.copy(isCardReady = false, isSwitchingDesign = false) }
                    readyCount.value = 0
                }
            }
        }
    }

    private fun onEdges(edges: CardEvent.Edges) {
        _uiState.update { it.copy(edges = it.edges + (it.edgeKey to edges), paintedEdgeKey = it.edgeKey) }
    }

    // Per attached view: every render the page reports is awaited onto the screen, then its edges are probed.
    suspend fun paintWhileAttached(onPainted: () -> Unit) {
        val host = _host.value ?: return
        coverStale = false
        readyCount.collectLatest { count ->
            if (count == 0) return@collectLatest
            val painted = withTimeoutOrNull(PAINT_TIMEOUT) {
                host.events.onSubscription { host.requestPaint() }.first { it is CardEvent.Painted }
            }
            if (painted == null) Logger.w(tag = TAG) { "no paint reply after $PAINT_TIMEOUT" }
            // A held cover lifts with the edges' answer, so the edge fade changes colour as the new card shows.
            if (_uiState.value.isSwitchingDesign) {
                withTimeoutOrNull(PAINT_TIMEOUT) { host.events.onSubscription { host.probeEdges() }.first { it is CardEvent.Edges } }
                _uiState.update { it.copy(isSwitchingDesign = false) }
            } else {
                host.probeEdges()
            }
            coverStale = true
            onPainted()
        }
    }

    // Only a painted, not-yet-captured card is worth a still: anything else would capture the cover itself.
    suspend fun captureCover() {
        val host = _host.value ?: return
        if (!coverStale) return
        coverStale = false
        val state = _uiState.value
        val image = attempt("capturing the card cover") { host.snapshot() }
        if (image == null) {
            coverStale = true
            return
        }
        _cover.value = CardCover(state.design, image)
    }

    private fun onCardError(error: CardEvent.Error) {
        _uiState.update { it.copy(isSwitchingDesign = false) }
        val state = _uiState.value
        Logger.w(tag = TAG) { "card error design=${state.design}: ${error.message}" }
        if (error.unsupported) {
            _uiState.update { it.copy(cardUnsupported = true) }
            return
        }
        _uiState.update { if (it.isCardReady) it else it.copy(cardFailed = true) }
        _events.tryEmit(ProfileCardEvent.CardFailed)
    }

    private fun openLink(href: String) {
        if (isWebUrl(href)) {
            _events.tryEmit(ProfileCardEvent.OpenLink(href))
        } else {
            Logger.w(tag = TAG) { "ignored non-web card link $href" }
        }
    }

    private fun load(force: Boolean = false) {
        if (loadJob?.isActive == true) {
            if (!force) return
            loadJob?.cancel()
        }
        _uiState.update { it.copy(loadFailed = false) }
        loadJob = viewModelScope.launch {
            val odinId = source.odinId()
            loadPosts(odinId)
            // A card stored during the read makes its answer stale; it reads again in this job, which others join.
            do {
                val savesAtRead = cardSaves
                val writtenAtRead = fieldsWritten.toMap()
                coroutineScope {
                    val defaults = async {
                        siteDefaults ?: attempt("site defaults") { source.siteDefaults(odinId) }?.also { siteDefaults = it }
                    }
                    val stored = async { attempt("saved card design") { source.savedDesign() } }
                    val circleList = async { attempt("card circles") { source.circles() } }
                    val attributes = attempt("profile attributes") { source.attributes() }
                    val loadedCircles = circleList.await()
                    val storedDesign = stored.await()
                    val loadedDefaults = defaults.await() ?: CardSiteDefaults()
                    if (savesAtRead != cardSaves) return@coroutineScope
                    val circlesLoaded = loadedCircles?.also { circles = it } != null
                    if (attributes == null) {
                        _uiState.update { it.copy(loadFailed = content == null) }
                    } else {
                        onLoaded(odinId, attributes, loadedDefaults, storedDesign, circlesLoaded, writtenAtRead)
                    }
                }
            } while (savesAtRead != cardSaves)
        }
    }

    private fun onLoaded(
        odinId: OdinId,
        attributes: List<ProfileAttribute>,
        defaults: CardSiteDefaults,
        storedDesign: String?,
        circlesLoaded: Boolean,
        fieldsWrittenAtRead: Map<String, Int>,
    ) {
        val photo = attributes.photoFor(CardAudience.Public)?.photoImageData()
        content = CardContent(odinId, attributes, defaults, photo)
        photo?.let { imageSrcAsync(it, CARD_IMAGE_MAX_EDGE) }
        val stored = attributes.profileCards()
        val storedPublic = stored.publicCard()
        val cardDesign = storedPublic?.design?.takeIf { it in CardDesign.all }
        val siteDesign = defaults.design?.takeIf { it in CardDesign.all }
        val useTemplate = storedDesign == null && siteDesign == null
        val saved = cardDesign ?: storedDesign ?: siteDesign ?: NEW_CARD_TEMPLATE.design
        val publicCard = storedPublic ?: ProfileCard(
            Uuid.NIL, Uuid.NIL, CardAudience.Public, saved,
            if (useTemplate) NEW_CARD_TEMPLATE.overrides else CardOverrides.EMPTY,
        )
        val held = _uiState.value.cards.associateBy { audienceKey(it.audience) }
        // The read can predate a fields write still out or landed since: the card shown keeps that edit.
        fun ProfileCard.keepingUnreadFields(): ProfileCard {
            val key = audienceKey(audience)
            val kept = held[key]?.takeIf { (fieldsWrittenAtRead[key] ?: 0) < (fieldsEdited[key] ?: 0) } ?: return this
            return copy(overrides = overrides.copy(fields = kept.overrides.fields))
        }
        val shownPublic = publicCard.keepingUnreadFields()
        val cards = (listOf(shownPublic) + circleCards(stored, shownPublic).map { it.keepingUnreadFields() }).sortedCards()
        circlesRead = circlesLoaded
        // A failed circles read leaves only the public card, which must not prune the circle tiles.
        if (circlesLoaded) viewModelScope.launch { attempt("pruning the stored tiles") { source.retainTiles(odinId.domainName, cards.mapTo(mutableSetOf()) { audienceKey(it.audience) }) } }
        _uiState.update {
            val selected = cards.firstOrNull { card -> card.audience.isSameAs(it.selectedAudience) }?.audience
            it.copy(
                loadFailed = false,
                savedDesign = saved,
                hasLocalPublicDesign = storedDesign != null,
                attributes = attributes,
                headerImage = defaults.header,
                circles = circles,
                cards = cards,
                selectedAudience = selected ?: CardAudience.Public,
                cardOwner = odinId.domainName,
            ).let(::withCircleSupport)
        }
        render()
    }

    // Circles without a template, saved in a design this build doesn't know, or on a server that can't keep circle cards, borrow the public card: that is what /card serves them.
    private fun circleCards(stored: List<ProfileCard>, publicCard: ProfileCard): List<ProfileCard> {
        val priorities = fixedCirclePriorities(circles)
        return circles.map { circle ->
            val audience = CardAudience.Circle(circle.id, circle.name)
            val priority = priorities.getValue(circle.id)
            val saved = stored.firstOrNull { it.audience.isSameAs(audience) }
            when {
                saved == null -> cardTemplateFor(audience)?.takeIf { source.supportsCircleCards }
                    ?.let { ProfileCard(Uuid.NIL, Uuid.NIL, audience, it.design, it.overrides, priority) }
                    ?: ProfileCard(Uuid.NIL, Uuid.NIL, audience, publicCard.design, publicCard.overrides, priority)
                saved.design in CardDesign.all -> saved.copy(audience = audience, priority = priority)
                else -> saved.copy(audience = audience, design = publicCard.design, overrides = publicCard.overrides, priority = priority)
            }
        }
    }

    // Thumbnails included, so the card never waits on posts.
    private fun loadPosts(odinId: OdinId) {
        if (postsFresh || postsJob?.isActive == true) return
        postsJob = viewModelScope.launch {
            val loaded = attempt("card posts") { source.posts(odinId) } ?: return@launch
            val withImages = loaded.map { it.post to it.image?.let { image -> imageSrcAsync(image, CARD_POST_IMAGE_MAX_EDGE) } }
            posts = withImages.map { (post, src) -> src?.await()?.let { post.copy(image = CardImage(it)) } ?: post }
            postsFresh = true
            _uiState.update { it.copy(postsVersion = it.postsVersion + 1) }
            render()
        }
    }

    private fun render(onUnchanged: (() -> Unit)? = null) {
        val state = _uiState.value
        _cover.update { cover -> cover?.takeIf { it.design == state.savedDesign } }
        if (content == null) return
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            val payload = payloadFor(state.design, state.selectedAudience) ?: return@launch
            if (payload != lastRendered) {
                lastRendered = payload
                if (_uiState.value.isExporting) renderDeferredByExport = true else _host.value?.render(payload)
            } else {
                onUnchanged?.invoke()
            }
        }
    }

    private suspend fun payloadFor(design: String, audience: CardAudience): CardPayload? {
        val content = content ?: return null
        val photo = content.attributes.photoFor(audience)?.photoImageData()
        val overrides = effectiveOverrides(design, audience)
        return buildCardPayload(
            odinId = content.odinId.domainName,
            attributes = content.attributes,
            design = design,
            photoSrc = photo?.let { imageSrcAsync(it, CARD_IMAGE_MAX_EDGE).await() },
            headerSrc = content.siteDefaults.header?.let { imageSrcAsync(it, CARD_IMAGE_MAX_EDGE).await() },
            tagLine = content.siteDefaults.tagLine,
            ownSrc = overrides.ownPhoto?.let { ownPhotoImage(it) }?.let { imageSrcAsync(it, CARD_IMAGE_MAX_EDGE).await() },
            linkThumbSrcs = linkThumbSrcs(content.attributes),
            posts = posts,
            audience = audience,
            overrides = overrides,
            visitorPreview = true,
        )
    }

    private fun effectiveOverrides(design: String, audience: CardAudience): CardOverrides {
        val state = _uiState.value
        val card = state.cards.firstOrNull { it.audience == audience }
        val stored = state.previewOverrides.takeIf { audience == state.selectedAudience } ?: card?.overrides ?: CardOverrides.EMPTY
        return card?.withDesign(design, stored)?.overrides ?: stored
    }

    // Null while the profile hasn't loaded, so the repository reads instead of mistaking "not loaded" for "no card stored".
    private fun storedCards(): List<ProfileCard>? =
        if (content == null) null else _uiState.value.cards.filter { it.id != Uuid.NIL }

    // A circle card borrowing the Public card follows it, as /card does; a stale copy would keep the replaced photo looking shared.
    private fun List<ProfileCard>.withPublicSaved(design: String, overrides: CardOverrides?): List<ProfileCard> {
        val before = firstOrNull { it.audience == CardAudience.Public } ?: return this
        val after = before.withDesign(design, overrides)
        return map { card ->
            when {
                card.audience == CardAudience.Public -> after
                card.isDefault && card.design == before.design && card.overrides == before.overrides -> card.copy(design = after.design, overrides = after.overrides)
                else -> card
            }
        }
    }

    private fun keepWritten(written: ProfileCard) {
        _uiState.update { state ->
            state.copy(cards = state.cards.map { c -> if (c.audience.isSameAs(written.audience)) c.copy(id = written.id, versionTag = written.versionTag) else c })
        }
    }

    private suspend fun linkThumbSrcs(attributes: List<ProfileAttribute>): Map<String, String> =
        attributes
            .filter { it.type == ProfileAttributeTypes.LINK && CardLinkLook.styleOf(it) == CardLinkLook.THUMB }
            .mapNotNull { CardLinkLook.thumbOf(it.data) }
            .mapNotNull { thumb -> ownPhotoImage(thumb)?.let { thumb.fileId to imageSrcAsync(it, CARD_IMAGE_MAX_EDGE) } }
            .mapNotNull { (fileId, src) -> src.await()?.let { fileId to it } }
            .toMap()

    private suspend fun ownPhotoImage(photo: CardOwnPhoto): HomebaseImageData? {
        _uiState.value.ownPhotoImages[photo.fileId]?.let { return it }
        val image = attempt("reading the card photo ${photo.fileId}") { photos?.image(photo) } ?: return null
        _uiState.update { it.copy(ownPhotoImages = it.ownPhotoImages + (photo.fileId to image)) }
        return image
    }

    // Once per image for the ViewModel's life, so a design switch never re-encodes; failures retry on the next show.
    private fun imageSrcAsync(image: HomebaseImageData, maxEdge: Int): Deferred<String?> {
        val key = ImageKey(image.driveId, image.fileId, image.payloadKey, image.lastModified, maxEdge)
        return imageSrcs.getOrPut(key) {
            viewModelScope.async {
                attempt("card image ${image.fileId}") { source.imageSrc(image, maxEdge) }
                    .also { if (it == null) failedImages += key }
            }
        }
    }

    private suspend fun <T> attempt(what: String, onFailure: (Exception) -> Unit = {}, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "$what failed" }
        onFailure(e)
        null
    }
}

private data class StaleTile(val card: ProfileCard, val key: String, val payload: CardPayload, val hash: String)

private fun List<ProfileCard>.sortedCards() =
    sortedWith(compareBy<ProfileCard> { it.audience !is CardAudience.Public }.thenBy { it.priority })

@OptIn(ExperimentalEncodingApi::class)
internal fun decodeCardPng(base64: String): ByteArray? {
    val bytes = try {
        Base64.decode(base64)
    } catch (e: IllegalArgumentException) {
        return null
    }
    return bytes.takeIf { contentTypeFromBytes(it) == "image/png" }
}
