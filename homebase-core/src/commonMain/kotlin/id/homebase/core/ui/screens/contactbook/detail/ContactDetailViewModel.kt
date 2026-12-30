@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.contactbook.detail

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.dropWhile
import kotlin.time.Clock
import id.homebase.core.contacts.RequestDirection
import id.homebase.core.ui.screens.contactbook.launchCircleToggle
import id.homebase.core.ui.screens.contactbook.resolveCircleMemberEntries
import id.homebase.core.ui.screens.contactbook.toggleBlockedReason
import id.homebase.core.ui.screens.contactbook.withCircle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.api.client.connections.ConnectionRequestOrigin
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.client.identity.PublicIdentityRepository
import id.homebase.api.client.identity.displayNameOrDomain
import id.homebase.api.client.follow.FollowProvider
import id.homebase.core.ui.screens.feed.following.FollowGraph
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Md5
import id.homebase.chat.conversationsettings.GroupInCommonItem
import id.homebase.chat.conversationsettings.collectConversationOverview
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.UnreviewBlockedException
import id.homebase.core.contacts.ConnectionRequestService
import id.homebase.core.contacts.IncomingConnectionRequestUiModel
import id.homebase.core.contacts.OutgoingConnectionRequestUiModel
import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.core.contactbook.ContactOverrideStore
import id.homebase.core.contactbook.EmergencyContactService
import id.homebase.core.contactbook.LocateVerifyStatus
import id.homebase.core.ui.navigation.Route
import id.homebase.core.ui.screens.contactbook.CircleMemberStatus
import id.homebase.core.ui.screens.contactbook.ConnectionRequestFailure
import id.homebase.core.ui.screens.contactbook.connectionRequestFailure
import id.homebase.core.ui.screens.contactbook.isTerminal
import id.homebase.core.ui.screens.contactbook.toCircleUuids
import id.homebase.core.ui.screens.contactbook.toCircleAddFailureReason
import id.homebase.core.ui.screens.contactbook.CircleAddFailureReason
import id.homebase.core.ui.screens.contactbook.unlistedCirclesOf
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.failureText
import id.homebase.resources.MR
import id.homebase.resources.circle_member_add_drive_access_denied
import id.homebase.resources.circle_member_add_sign_in_first
import id.homebase.core.ui.screens.contactbook.CircleAccessState
import id.homebase.core.ui.screens.contactbook.ContactState
import id.homebase.core.ui.screens.contactbook.circleAccessState
import id.homebase.core.ui.screens.contactbook.contactStateOf
import id.homebase.core.ui.screens.contactbook.personalCirclesFor
import id.homebase.core.ui.screens.contactbook.reviewCircleGroups
import id.homebase.core.ui.screens.contactbook.components.IncomingRequestSummary
import id.homebase.core.ui.screens.contactbook.isAccessRevoked
import id.homebase.core.contacts.pendingRequestDirection
import id.homebase.core.ui.screens.contactbook.isListedInContactBook
import id.homebase.core.ui.screens.contactbook.isPersonalKind
import id.homebase.core.ui.screens.contactbook.CircleMembersUi
import id.homebase.core.ui.screens.contactbook.model.ContactBookEntry
import id.homebase.core.ui.screens.contactbook.ContactSaveResult
import id.homebase.core.ui.screens.contactbook.model.ContactBookSource
import id.homebase.core.ui.screens.contactbook.model.ContactFieldOverlay
import id.homebase.core.ui.screens.contactbook.model.toContactBookEntry
import id.homebase.core.ui.screens.contactbook.resolveCircleDrives
import id.homebase.core.ui.screens.contactbook.saveContactDraft
import id.homebase.core.ui.screens.contactbook.saveContactEdit
import id.homebase.core.ui.screens.contactbook.withOverride
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val TAG = "ContactDetailViewModel"
private const val OVERVIEW_MESSAGE_CAP = 1000

// The push transition's shared avatar needs the header in the very first frame, before the collector runs.
internal fun seededDetailEntry(
    contacts: List<Contact>,
    uniqueId: String,
    overrides: Map<Uuid, ContactFieldOverlay>,
): ContactBookEntry? = contacts.firstOrNull { it.uniqueId.toString() == uniqueId }
    ?.toContactBookEntry()
    ?.let { it.withOverride(overrides[it.uniqueId]) }

class ContactDetailViewModel(
    savedStateHandle: SavedStateHandle,
    private val contactRepository: ContactRepository,
    private val contactInfo: ContactInfoGateway,
    private val conversationService: ConversationService,
    private val conversationStream: ConversationStream,
    private val chatMessageStream: ChatMessageStream,
    private val connectionService: ConnectionService,
    private val connectionRequestService: ConnectionRequestService,
    private val connectionNetworkProvider: ConnectionNetworkProvider,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val credentialsManager: CredentialsManager,
    private val emergencyContacts: EmergencyContactService,
    private val overrideStore: ContactOverrideStore,
    private val publicIdentityRepository: PublicIdentityRepository,
    private val followProvider: FollowProvider,
    private val followGraph: FollowGraph,
) : ViewModel() {

    /**
     * Public profile (name/status) for a not-yet-connected identity, fetched from their
     * `sitedata.json` — the only profile data readable before connecting. Overlaid onto the
     * synthetic entry so a pending incoming request shows a real name instead of the bare
     * domain (#921). Null until resolved, or when the host is unreachable (best-effort — never
     * blocks Accept/Reject).
     */
    private val _publicIdentity = MutableStateFlow<id.homebase.api.client.identity.PublicIdentity?>(null)

    /** domain we last fetched the public profile for, so the collector only fires one lookup per
     *  contact rather than on every combine emission. */
    private var publicIdentityLoadedFor: String? = null

    /** The synced (pre-override) entry for the contact in view — the baseline for save diffs. */
    private var syncedEntry: ContactBookEntry? = null

    /** (uniqueId, versionTag) we last fetched ext_data for, to avoid re-fetching unchanged. */
    private var extLoadedFor: Pair<Uuid, Uuid?>? = null

    /** Latest circle-membership snapshot + contact list, cached from the init collector so
     *  [onCircleClicked] can build the circle-detail dialog without
     *  re-subscribing to the flows themselves. */
    private var latestCirc: id.homebase.core.contacts.CircleMembershipState? = null
    private var latestContacts: List<ContactBookEntry> = emptyList()

    /**
     * Fetches the on-demand `ext_data` payload (Experience / Bio rich-text) once per contact version
     * and folds the Experience attribute into state. [ContactRepository.loadExtData] is a cheap no-op
     * (returns null) when the contact has no such payload.
     */
    private fun loadExtData(contact: Contact) {
        val key = contact.uniqueId to contact.versionTag
        if (extLoadedFor == key) return
        extLoadedFor = key
        viewModelScope.launch {
            val experience = contactRepository.loadExtData(contact)?.experience
            _uiState.update { it.copy(experience = experience, experienceImage = null) }
            // The Experience attribute references its image by payload key; fetch the bytes too.
            val imageKey = experience?.imageKey?.takeIf { it.isNotBlank() }
            if (imageKey != null) {
                val bytes = contactRepository.loadPayloadBytes(contact, imageKey)
                if (bytes != null && _uiState.value.experience === experience) {
                    _uiState.update { it.copy(experienceImage = bytes) }
                }
            }
        }
    }

    private val route = savedStateHandle.toRoute<Route.ContactBookDetail>()

    /** The drive whose temporal grant gates "can I locate this contact in an emergency?". */

    private val _uiState = MutableStateFlow(
        ContactDetailUiState(
            entry = seededDetailEntry(contactRepository.contacts.value, route.uniqueId, overrideStore.overrides.value),
        )
    )
    val uiState: StateFlow<ContactDetailUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ContactDetailEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ContactDetailEvent> = _events.asSharedFlow()

    /** odinId for this contact (route arg first, else the resolved contact). */
    private val odinId: String?
        get() = route.odinId?.ifBlank { null } ?: _uiState.value.entry?.odinId?.ifBlank { null }

    private data class DetailBundle(
        val contacts: List<ContactBookEntry>,
        val conn: id.homebase.core.contacts.ConnectionState,
        val circ: id.homebase.core.contacts.CircleMembershipState,
        val incoming: List<IncomingConnectionRequestUiModel>,
        val outgoing: List<OutgoingConnectionRequestUiModel>,
    )

    /** The three independently-changing inputs the state collector folds into [ContactDetailUiState]. */
    private data class CollectorInputs(
        val bundle: DetailBundle,
        val overrides: Map<Uuid, id.homebase.core.ui.screens.contactbook.model.ContactFieldOverlay>,
        val publicIdentity: id.homebase.api.client.identity.PublicIdentity?,
    )

    init {
        // Self-sufficient on deep-link: ensure the repo has loaded even if the list wasn't opened.
        viewModelScope.launch { contactRepository.ensureLoaded() }
        // Idempotent — makes pending-request state available even on a deep-link into detail.
        viewModelScope.launch { connectionRequestService.start() }
        loadFollowing()
        // Read on Feed's sign-in: a read that found none is asked again once Feed signs in.
        val feedSignInAtStart = followGraph.feedSignIn.value
        viewModelScope.launch {
            followGraph.feedSignIn.dropWhile { it == feedSignInAtStart }.filterNotNull().collect { loadFollowing() }
        }
        // Keep the entry + connection status live (an edit / block reflects immediately).
        viewModelScope.launch {
            val selfDomain = runCatching { credentialsManager.getActiveDomain()?.domainName }.getOrNull()
            combine(
                combine(
                    contactRepository.contacts.map { list -> list.mapNotNull { it.toContactBookEntry() } },
                    connectionService.connections,
                    connectionService.circles,
                    connectionRequestService.incomingRequests,
                    connectionRequestService.outgoingRequests,
                ) { contacts, conn, circ, incoming, outgoing ->
                    DetailBundle(contacts, conn, circ, incoming, outgoing)
                },
                overrideStore.overrides,
                _publicIdentity,
            ) { bundle, overrides, publicIdentity ->
                CollectorInputs(bundle, overrides, publicIdentity)
            }
                .collect { (bundle, overrides, publicIdentity) ->
                val contacts = bundle.contacts
                val conn = bundle.conn
                val circ = bundle.circ
                latestCirc = circ
                latestContacts = contacts
                val synced = contacts.find { it.uniqueId.toString() == route.uniqueId }
                    ?: syntheticEntry()
                syncedEntry = synced
                // Load this contact's override (bulk app-data tier) and its on-demand ext_data
                // (Experience/Bio) on first view; cheap no-ops after.
                contactRepository.contacts.value
                    .firstOrNull { it.uniqueId.toString() == route.uniqueId }
                    ?.let { rawContact ->
                        overrideStore.hydrate(rawContact)
                        loadExtData(rawContact)
                    }
                val baseEntry = synced?.withOverride(overrides[synced.uniqueId])
                // Before connecting there's no synced contact record, so the entry is synthetic
                // (name = bare domain, no status/bio). Overlay the public profile so a pending
                // requester shows a real name/status/bio (#921). Only fill blanks — never clobber
                // a saved contact's own edited fields.
                val entry = if (baseEntry != null && publicIdentity != null &&
                    baseEntry.odinId?.equals(publicIdentity.odinId.domainName, ignoreCase = true) == true
                ) {
                    baseEntry.copy(
                        displayName = baseEntry.displayName
                            .takeIf { it.isNotBlank() && !it.equals(baseEntry.odinId, ignoreCase = true) }
                            ?: publicIdentity.displayNameOrDomain(),
                        status = baseEntry.status?.takeIf { it.isNotBlank() } ?: publicIdentity.status,
                        shortBio = baseEntry.shortBio?.takeIf { it.isNotBlank() }
                            ?: publicIdentity.shortBioSummary,
                    )
                } else {
                    baseEntry
                }
                val domain = entry?.odinId
                val isSelf = selfDomain != null && domain?.equals(selfDomain, ignoreCase = true) == true
                val registration = domain?.let { d ->
                    conn.map.entries.firstOrNull { it.key.domainName.equals(d, ignoreCase = true) }?.value
                }
                val status = registration?.status
                // Resolved to a saved contact's name when we have one, else the raw introducer domain.
                val introducedByName = registration
                    ?.takeIf {
                        it.connectionRequestOrigin == ConnectionRequestOrigin.Introduction &&
                            it.introducerOdinId != null
                    }
                    ?.introducerOdinId?.domainName?.let { introducer ->
                        contacts.firstOrNull { it.odinId.equals(introducer, ignoreCase = true) }
                            ?.displayName ?: introducer
                    }
                // Taken once: the direction and the review gate below both derive from it,
                // so the two can't disagree.
                val incomingRequest = domain?.let { d ->
                    bundle.incoming.firstOrNull { it.senderOdinId.domainName.equals(d, ignoreCase = true) }
                }
                val requestDirection = domain?.let { d ->
                    pendingRequestDirection(
                        status,
                        hasIncoming = incomingRequest != null,
                        hasOutgoing = bundle.outgoing.any { it.recipientOdinId.domainName.equals(d, ignoreCase = true) },
                    )
                }
                val pendingIncoming = requestDirection == RequestDirection.INCOMING
                // Real membership comes from circ.circlesFor and pending deposits from the
                // registration, so both update with the next refresh.
                val pendingCircleIds = registration?.accessGrant?.pendingCircleIds
                    .orEmpty()
                    .map { it.toHexString() }
                    .toSet()
                fun RedactedCircleDefinition.isChip() = isPersonalKind() && isListedInContactBook()
                val realCircles = domain?.let { d -> circ.circlesFor(d) }.orEmpty().filter { it.isChip() }
                val realIds = realCircles.map { it.id.lowercase() }.toSet()
                val pendingMatched = pendingCircleIds
                    .mapNotNull { pid -> circ.circles.map { it.circle }.firstOrNull { it.id.equals(pid, ignoreCase = true) } }
                val pendingCircles = pendingMatched
                    .filter { it.isChip() && it.id.lowercase() !in realIds }
                // Waiting on the app that owns them to mint the grants. A third list, not merged
                // into pending: they clear by different means, and only one of them resolves on
                // its own. Without this they were selected in the review and then rendered
                // nowhere at all.
                val pendingIds = pendingCircles.map { it.id.lowercase() }.toSet()
                // Built from the entry, not from a lookup: the server keeps reporting a circle
                // that was deleted after the review, precisely so the owner can see something is
                // stuck. Requiring a local definition would hide exactly that case.
                val awaitingEntries = registration?.accessGrant?.awaitingApps
                    .orEmpty()
                    .filter { entry ->
                        entry.circleIdHex !in realIds && entry.circleIdHex !in pendingIds &&
                            circ.circles.firstOrNull { it.circle.id.equals(entry.circleIdHex, ignoreCase = true) }?.circle?.isListedInContactBook() != false
                    }

                val circleItems = (
                    realCircles.map {
                        ContactCircleUi(
                            it.id,
                            it.name,
                            pending = false,
                            emoji = it.emoji,
                            // Membership alone overstates it: a read grant without its storage
                            // key reads as access the contact cannot actually exercise.
                            accessState = registration?.circleAccessState(it.id),
                            disabled = it.disabled,
                        )
                    } +
                        pendingCircles.map {
                            ContactCircleUi(
                                it.id,
                                it.name,
                                pending = true,
                                emoji = it.emoji,
                                accessState = CircleAccessState.Pending,
                                disabled = it.disabled,
                            )
                        } +
                        awaitingEntries.map { entry ->
                            val known = circ.circles.map { c -> c.circle }
                                .firstOrNull { c -> c.id.equals(entry.circleIdHex, ignoreCase = true) }
                            ContactCircleUi(
                                id = entry.circleIdHex,
                                // The server's name is authoritative and current; the local
                                // definition only fills in when the circle is gone from it.
                                // Blank when the circle is gone; the chip resolves the label,
                                // since strings live in the UI layer.
                                name = entry.circleName ?: known?.name.orEmpty(),
                                pending = false,
                                emoji = known?.emoji,
                                accessState = CircleAccessState.AwaitingApp,
                                awaitingAppName = entry.appName,
                                awaitsOwner = entry.awaitsOwner,
                            )
                        }
                    )
                    // An awaiting entry survives a blank name on purpose: the server keeps
                    // reporting a deleted circle so the owner can see it is stuck, and dropping
                    // it here would restore exactly the silence that was the problem.
                    .filter { it.name.isNotBlank() || it.accessState == CircleAccessState.AwaitingApp }
                    .distinctBy { it.id.lowercase() }
                    .sortedBy { it.name.lowercase() }
                val requestUnderReview = incomingRequest.takeIf { pendingIncoming }
                val contactState = contactStateOf(registration, domain?.let { d -> circ.personalCirclesFor(d) }.orEmpty())
                val groups = circ.reviewCircleGroups()
                _uiState.update {
                    it.copy(
                        entry = entry,
                        connectionStatus = status,
                        isAccessRevoked = registration?.isAccessRevoked() == true,
                        needsReview = contactState == ContactState.New,
                        reviewCircleGroups = groups,
                        canEditAccess = contactState != null && contactState != ContactState.New && circ.isLoaded,
                        access = it.access?.takeIf { status == ConnectionStatus.Connected }
                            ?.withHeld(groups.heldAmong(circleItems))
                            ?.copy(unlisted = domain?.let(circ::unlistedCirclesOf).orEmpty()),
                        circles = circleItems,
                        circleDetail = it.circleDetail?.let { open ->
                            open.withCircle(circ.circles.firstOrNull { c -> c.circle.id.equals(open.circleId, ignoreCase = true) }?.circle, connectionService::changesHere)
                        },
                        connectionStatuses = conn.statusByDomain(),
                        isLoading = false,
                        isSelf = isSelf,
                        requestDirection = requestDirection,
                        introducedByName = introducedByName,
                        requestReview = requestUnderReview?.let { request ->
                            (it.requestReview ?: ReviewSheetState()).copy(
                                introducedBy = request.introducerOdinId?.domainName,
                                incomingRequest = IncomingRequestSummary(
                                    receivedAtMs = request.receivedTimestampMilliseconds.milliseconds,
                                    message = request.message,
                                ),
                            )
                        },
                    )
                }
                // Fetch the public profile once for a not-yet-connected identity so the pending
                // request card can show name/status. Best-effort — failure just leaves the domain.
                if (domain != null && status != ConnectionStatus.Connected &&
                    publicIdentityLoadedFor != domain
                ) {
                    publicIdentityLoadedFor = domain
                    loadPublicProfile(domain)
                }
            }
        }
        loadConversationOverview()
    }

    /**
     * Resolve a not-yet-connected identity's public profile (best-effort) and publish it to
     * [_publicIdentity], which the state collector overlays onto the entry. A failure (host
     * unreachable / no sitedata) leaves [_publicIdentity] null and the UI falls back to the
     * bare domain — Accept/Reject is never gated on this. See #921.
     */
    private fun loadPublicProfile(domain: String) {
        val odin = runCatching { OdinId(domain) }.getOrNull() ?: return
        viewModelScope.launch {
            val identity = runCatching { publicIdentityRepository.resolve(odin) }.getOrNull()
            if (identity != null) _publicIdentity.value = identity
        }
    }

    private fun syntheticEntry(): ContactBookEntry? {
        val domain = route.odinId?.ifBlank { null } ?: return null
        val uid = runCatching { Uuid.parse(route.uniqueId) }.getOrNull() ?: return null
        return ContactBookEntry(
            uniqueId = uid,
            fileId = uid,
            versionTag = null,
            odinId = domain,
            displayName = domain,
            source = ContactBookSource.CONNECTION,
        )
    }

    // region Circles

    /** Opens the circle-detail dialog for [circleId] — real members synchronously (already
     *  bundled with the loaded circle list), then an async pending-roster fan-out. Always
     *  view-only from this screen (manageable = false): circle membership is managed from the
     *  Circles tab, not from a contact's page. */
    fun onCircleClicked(circleId: String) {
        val circ = latestCirc ?: return
        val match = circ.circles.firstOrNull { it.circle.id.equals(circleId, ignoreCase = true) } ?: return
        val domain = odinId
        val memberDomains = match.members.map { it.domainName }.toSet()
        val members = resolveCircleMemberEntries(memberDomains, latestContacts).sortedBy { it.sortKey }
        // Members and pending deposits come out of the one circle snapshot, so the roster is
        // complete the moment the dialog opens — no second read, and no window where the two
        // lists disagree about who has converted.
        val pendingDomains = match.pendingMembers
            .map { it.odinId.domainName }
            .filterNot { d -> memberDomains.any { it.equals(d, ignoreCase = true) } }
            .toSet()
        val pending = resolveCircleMemberEntries(pendingDomains, latestContacts)
            .sortedBy { it.sortKey }
        val isRealMember = domain != null && memberDomains.any { it.equals(domain, ignoreCase = true) }
        val isPendingMember = domain != null && pendingDomains.any { it.equals(domain, ignoreCase = true) }
        val viewerEntry = domain?.let { d -> latestContacts.firstOrNull { it.odinId.equals(d, ignoreCase = true) } }
            ?: syncedEntry
        _uiState.update {
            it.copy(
                circleDetail = CircleMembersUi(
                    circleId = match.circle.id,
                    circleName = match.circle.name,
                    circleEmoji = match.circle.emoji,
                    manageable = false,
                    disabled = match.circle.disabled,
                    toggleBlockedReason = match.circle.toggleBlockedReason(connectionService::changesHere),
                    members = members,
                    pendingMembers = pending,
                    isLoading = false,
                    drives = resolveCircleDrives(match.circle),
                    viewerStatus = when {
                        isRealMember -> CircleMemberStatus.Member
                        isPendingMember -> CircleMemberStatus.Pending
                        else -> null
                    },
                    viewerContactId = viewerEntry?.uniqueId,
                ),
            )
        }
    }

    private fun onCircleEnabledChanged(circleId: String, enabled: Boolean) {
        if (_uiState.value.circleDetail?.togglingEnabled == true) return
        viewModelScope.launchCircleToggle(connectionService, circleId, enabled) { f ->
            _uiState.update { s -> s.copy(circleDetail = s.circleDetail?.let { if (it.circleId == circleId) f(it) else it }) }
        }
    }

    fun onCircleDetailDismiss() {
        _uiState.update { it.copy(circleDetail = null) }
    }

    // endregion

    /** Loads media + groups-in-common ONLY when a 1:1 conversation already exists. */
    private fun loadConversationOverview() {
        val domain = odinId ?: return
        viewModelScope.launch {
            val items = conversationStream.conversations.value.items
            val convo = items.firstOrNull { c ->
                !c.isGroupConversation && c.participants.any { it.domainName.equals(domain, true) }
            } ?: return@launch

            val groups = items
                .filter { it.isGroupConversation && it.participants.any { p -> p.domainName.equals(domain, true) } }
                .map { GroupInCommonItem(it.id, it.name, it.avatarModel) }

            _uiState.update { it.copy(conversationId = convo.id, groupsInCommon = groups, overviewLoading = true) }

            try {
                val batch = chatMessageStream.fetchMessages(convo.id, limit = OVERVIEW_MESSAGE_CAP)
                val overview = withContext(Dispatchers.Default) { collectConversationOverview(batch) }
                _uiState.update { it.copy(overview = overview, overviewLoading = false) }
            } catch (e: Exception) {
                Logger.e(e, TAG) { "Failed to load contact overview" }
                _uiState.update { it.copy(overviewLoading = false) }
            }
        }
    }

    // Both directions, read separately: unknown (null) hides that part, so an identity we cannot ask about is
    // not offered Follow, and a failed read never shows as "doesn't follow you".
    private fun loadFollowing() {
        val id = odinId ?: return
        viewModelScope.launch {
            val following = runCatching { followProvider.getFollowing(OdinId(id)) }
                .onFailure { Logger.w(throwable = it, tag = "ContactDetail") { "isFollowing $id failed: ${it.message}" } }
            _uiState.update {
                it.copy(
                    isFollowing = following.map { def -> def != null }.getOrNull(),
                    followingSince = following.getOrNull()?.followedAt,
                )
            }
        }
        viewModelScope.launch {
            val followedBy = runCatching { followProvider.getFollower(OdinId(id)) }
                .onFailure { Logger.w(throwable = it, tag = "ContactDetail") { "isFollowedBy $id failed: ${it.message}" } }
            _uiState.update {
                it.copy(
                    isFollowedBy = followedBy.map { def -> def != null }.getOrNull(),
                    followedBySince = followedBy.getOrNull()?.followedAt,
                )
            }
        }
    }

    // Optimistic, rolled back on failure. A new follow pulls their existing posts into the feed.
    private fun handleFollowToggled() {
        val id = odinId ?: return
        val was = _uiState.value.isFollowing ?: return
        val wasSince = _uiState.value.followingSince
        // A new follow starts now; the server's own time replaces it the next time the page opens
        _uiState.update { it.copy(isFollowing = !was, followingSince = if (was) null else Clock.System.now().toEpochMilliseconds()) }
        viewModelScope.launch {
            try {
                // Through the shared lists, so the feed row and Contacts' filters follow along
                if (was) followGraph.unfollow(id) else followGraph.follow(id)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = "ContactDetail") { "follow toggle $id failed: ${t.message}" }
                _uiState.update { it.copy(isFollowing = was, followingSince = wasSince) }
                _events.tryEmit(ContactDetailEvent.FollowFailed)
            }
        }
    }

    fun onAction(action: ContactDetailAction) {
        when (action) {
            ContactDetailAction.MessageClicked -> handleMessage()
            ContactDetailAction.FollowToggled -> handleFollowToggled()
            ContactDetailAction.SyncClicked -> handleSync()
            ContactDetailAction.RebuildConversationClicked -> handleRebuildConversation()
            ContactDetailAction.EditClicked -> _uiState.update { it.copy(editOpen = true) }
            ContactDetailAction.CloseEdit -> _uiState.update { it.copy(editOpen = false) }
            is ContactDetailAction.SaveContact -> handleSave(action)
            ContactDetailAction.DeleteClicked -> _uiState.update { it.copy(confirm = ContactDetailConfirm.DELETE) }
            ContactDetailAction.BlockClicked -> _uiState.update { it.copy(confirm = ContactDetailConfirm.BLOCK) }
            ContactDetailAction.DisconnectClicked ->
                _uiState.update { it.copy(confirm = ContactDetailConfirm.DISCONNECT) }
            ContactDetailAction.RejectRequestClicked -> handleRequestAction(
                event = ContactDetailEvent.RequestRejected,
            ) { connectionRequestService.rejectIncomingRequest(it) }
            ContactDetailAction.CancelRequestClicked -> handleRequestAction(
                event = ContactDetailEvent.RequestCancelled,
            ) { connectionRequestService.cancelOutgoingRequest(it) }
            ContactDetailAction.UnblockClicked -> handleUnblock()
            ContactDetailAction.RemoveBlockedClicked ->
                _uiState.update { it.copy(confirm = ContactDetailConfirm.REMOVE_BLOCKED) }
            ContactDetailAction.ConfirmYes -> handleConfirm()
            ContactDetailAction.ConfirmDismiss -> _uiState.update { it.copy(confirm = null) }
            is ContactDetailAction.OpenMedia -> _uiState.update { it.copy(fullScreenMedia = action.item) }
            ContactDetailAction.CloseMedia -> _uiState.update { it.copy(fullScreenMedia = null) }
            ContactDetailAction.SeeAllMediaClicked ->
                _uiState.value.conversationId?.let {
                    _events.tryEmit(ContactDetailEvent.SeeAllMedia(it.toString()))
                }
            is ContactDetailAction.OpenGroup ->
                _events.tryEmit(ContactDetailEvent.OpenConversation(action.conversationId))
            ContactDetailAction.BackClicked -> _events.tryEmit(ContactDetailEvent.Back)

            ContactDetailAction.ReviewClicked -> openReview()
            ContactDetailAction.ReviewDismissed ->
                _uiState.update { it.copy(review = null) }
            is ContactDetailAction.ReviewSubmitted -> submitReview(action.circleIds)
            is ContactDetailAction.RequestReviewSubmitted -> acceptReviewedRequest(action.circleIds)

            ContactDetailAction.EditAccessClicked -> openAccess()
            is ContactDetailAction.AccessChanged -> onAccessAction(action.action)

            ContactDetailAction.UnreviewClicked ->
                _uiState.update { it.copy(unreview = UnreviewState()) }
            ContactDetailAction.UnreviewDismissed ->
                _uiState.update { if (it.unreview?.isSubmitting == true) it else it.copy(unreview = null) }
            ContactDetailAction.UnreviewConfirmed -> submitUnreview()
            ContactDetailAction.UnreviewLeavingCirclesConfirmed -> submitUnreview(leavingCircles = true)
            is ContactDetailAction.CircleClicked -> onCircleClicked(action.circleId)
            ContactDetailAction.CircleDetailDismiss -> onCircleDetailDismiss()
            is ContactDetailAction.CircleEnabledChanged -> onCircleEnabledChanged(action.circleId, action.enabled)
            is ContactDetailAction.CircleMemberClicked -> _events.tryEmit(
                ContactDetailEvent.OpenOtherContact(action.entry.uniqueId.toString(), action.entry.odinId)
            )
        }
    }

    private fun handleMessage() {
        val domain = odinId ?: return
        viewModelScope.launch {
            val id = try {
                conversationService.oneOnOneConversationId(OdinId(domain))
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.tryEmit(ContactDetailEvent.Error)
                return@launch
            }
            _events.tryEmit(ContactDetailEvent.OpenConversation(id))
        }
    }

    private fun handleRebuildConversation() {
        val conversationId = _uiState.value.conversationId ?: return
        viewModelScope.launch {
            val event = try {
                repairEventFor(conversationService.rebuildOneOnOneConversation(conversationId).outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "Rebuild of 1:1 conversation $conversationId failed" }
                ContactDetailEvent.ConversationRebuildFailed
            }
            _events.tryEmit(event)
        }
    }

    /**
     * Best-effort server-side enrichment from the identity's public profile. The endpoint is
     * fire-and-forget (202 Accepted) and the enriched contact lands later via drive sync, so we
     * just acknowledge the request — there's no success/failure to report back synchronously.
     */
    private fun handleSync() {
        val domain = odinId ?: return
        val peer = OdinId(domain)
        _events.tryEmit(ContactDetailEvent.SyncStarted)
        viewModelScope.launch {
            contactInfo.resync(peer)
            verifyLocateAccess(peer)
        }
    }

    /**
     * Preflight (via [EmergencyContactService]) whether we currently hold temporal read access to
     * [peer]'s location drive and reconcile the cached `iCanLocate` flag against it: access → set
     * the flag and surface the newest-data timestamp; a definitive negative → drop the timestamp
     * (never the flag, #961); inconclusive → leave both untouched.
     */
    private suspend fun verifyLocateAccess(peer: OdinId) {
        when (val status = emergencyContacts.refresh(peer)) {
            is LocateVerifyStatus.Active -> {
                _uiState.update {
                    it.copy(locateNewestDataAt = status.newestModifiedMs?.let(::UnixTimeUtc))
                }
                val entry = _uiState.value.entry
                val versionTag = entry?.versionTag
                if (entry != null && versionTag != null && !entry.iCanLocate) {
                    runCatching { emergencyContacts.setICanLocate(peer, entry.uniqueId, versionTag) }
                        .onFailure { Logger.w(it, TAG) { "setICanLocate failed for ${peer.domainName}" } }
                }
            }

            is LocateVerifyStatus.Broken -> _uiState.update { it.copy(locateNewestDataAt = null) }

            LocateVerifyStatus.Loading, is LocateVerifyStatus.Unreachable -> Unit
        }
    }

    private fun registrationOf(domain: String) = connectionService.connections.value.map.entries
        .firstOrNull { it.key.domainName.equals(domain, ignoreCase = true) }?.value

    private fun openAccess() {
        val domain = _uiState.value.entry?.odinId ?: return
        val registration = registrationOf(domain)
        val unlisted = connectionService.circles.value.unlistedCirclesOf(domain)
        _uiState.update {
            if (!it.canEditAccess) return@update it
            it.copy(
                access = AccessEditState(
                    introducedBy = registration?.introducerOdinId?.domainName,
                    connectedAtMs = registration?.created,
                    held = it.reviewCircleGroups.heldAmong(it.circles),
                    unlisted = unlisted,
                ),
            )
        }
    }

    private fun onAccessAction(action: AccessEditAction) {
        val (next, change) = _uiState.value.access?.on(action) ?: return
        _uiState.update { it.copy(access = next) }
        if (change != null) submitAccess(change)
    }

    private fun submitAccess(change: AccessChange) {
        val odinId = OdinId(_uiState.value.entry?.odinId ?: return)
        val names = _uiState.value.reviewCircleGroups
        viewModelScope.launch {
            val failure = connectionService.changeAccess(odinId, change.add.toCircleUuids(), change.remove.toCircleUuids())
                ?.let { AccessFailure(names.namesOf(it.circleIds.mapTo(mutableSetOf()) { id -> id.toHexString() }), it.cause.accessFailureText()) }
            _uiState.update { s ->
                s.copy(access = s.access?.let { if (failure == null) it.copy(isSubmitting = false, done = true) else it.failed(failure) })
            }
        }
    }

    private suspend fun Throwable.accessFailureText(): String = when (toCircleAddFailureReason()) {
        CircleAddFailureReason.SignInFirst -> TranslationUtil.getString(MR.string.circle_member_add_sign_in_first)
        CircleAddFailureReason.DriveAccessDenied -> TranslationUtil.getString(MR.string.circle_member_add_drive_access_denied)
        else -> failureText()
    }

    private fun openReview() {
        val domain = _uiState.value.entry?.odinId?.lowercase() ?: return
        val registration = registrationOf(domain)
        _uiState.update {
            it.copy(
                review = ReviewSheetState(
                    introducedBy = registration?.introducerOdinId?.domainName,
                    connectedAtMs = registration?.created,
                    alreadyHeldCircleIds = connectionService.circles.value
                        .circlesFor(domain)
                        .map { c -> c.id }
                        .toSet(),
                ),
            )
        }
    }

    /**
     * One call stamps the review and enrols the picked circles. Failure keeps the sheet open with
     * the error rather than dropping the selection — the call is idempotent, so retrying the
     * whole thing is safe.
     */
    private fun submitReview(circleIds: Set<String>) {
        val odinId = _uiState.value.entry?.odinId ?: return
        val open = _uiState.value.review ?: return
        _uiState.update { it.copy(review = open.copy(isSubmitting = true, failed = false)) }
        viewModelScope.launch {
            try {
                connectionService.reviewConnection(
                    OdinId(odinId),
                    circleIds.map { Uuid.parseHex(it) },
                )
                _events.tryEmit(ContactDetailEvent.ReviewCompleted)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "Review of $odinId failed" }
                _uiState.update {
                    it.copy(review = open.copy(isSubmitting = false, failed = true))
                }
            }
        }
    }

    /**
     * Accepting stamps the review server-side, so the reviewed circles ride the accept call. On
     * success the request leaves the incoming list and the collector drops [ContactDetailUiState.requestReview].
     */
    private fun acceptReviewedRequest(circleIds: Set<String>) {
        val odinId = _uiState.value.entry?.odinId ?: return
        val open = _uiState.value.requestReview ?: return
        if (open.isSubmitting) return
        _uiState.update {
            it.copy(requestReview = it.requestReview?.copy(isSubmitting = true, failed = false))
        }
        viewModelScope.launch {
            try {
                connectionRequestService.acceptIncomingRequest(
                    OdinId(odinId),
                    circleIds.toCircleUuids(),
                )
                _uiState.update { it.copy(requestReview = it.requestReview?.copy(isSubmitting = false)) }
                _events.tryEmit(ContactDetailEvent.RequestAccepted)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "Accepting $odinId from the review failed" }
                val failure = e.connectionRequestFailure()
                _uiState.update {
                    it.copy(
                        requestReview = it.requestReview
                            ?.copy(isSubmitting = false, failed = !failure.isTerminal),
                    )
                }
                if (failure.isTerminal) emitConnectionError(e)
            }
        }
    }

    /**
     * Clear the review stamp. Revokes nothing, unless [leavingCircles]: then the contact is first taken out of the
     * circles the server named as blocking it.
     */
    private fun submitUnreview(leavingCircles: Boolean = false) {
        if (_uiState.value.unreview?.isSubmitting == true) return
        val odinId = OdinId(_uiState.value.entry?.odinId ?: return)
        _uiState.update { it.copy(unreview = (it.unreview ?: UnreviewState()).copy(isSubmitting = true, failed = false)) }
        viewModelScope.launch {
            try {
                if (leavingCircles) connectionService.clearReviewLeavingCircles(odinId, _uiState.value.unreview?.blockingCircles.orEmpty())
                else connectionService.clearConnectionReview(odinId)
                _uiState.update { it.copy(unreview = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnreviewBlockedException) {
                _uiState.update { it.copy(unreview = UnreviewState(blockingCircles = e.circles, failed = leavingCircles)) }
            } catch (e: Exception) {
                Logger.w(e, TAG) { "Un-review of $odinId failed" }
                _uiState.update { it.copy(unreview = UnreviewState(failed = true)) }
            }
        }
    }

    private fun handleSave(action: ContactDetailAction.SaveContact) {
        val editing = _uiState.value.entry
        val synced = syncedEntry
        _uiState.update { it.copy(editOpen = false) }
        viewModelScope.launch {
            // Any *identity* contact (has an odinId) is enriched on sync — from the peer's
            // ProfileDrive when connected, else from their public profile card — and the merge
            // overwrites content per-leaf, so its edits must go to the enrichment-proof override
            // (not just connected ones; connection status can also flip later). Only a pure manual
            // contact (no odinId) is never synced, so its primaries write to content as normal.
            val result = if (editing != null && synced != null) {
                saveContactEdit(
                    store = overrideStore,
                    repo = contactRepository,
                    useOverride = !synced.odinId.isNullOrBlank() && synced.versionTag != null,
                    editing = editing,
                    synced = synced,
                    draft = action.draft,
                    additionalPhones = action.additionalPhones,
                    additionalEmails = action.additionalEmails,
                    photo = action.photo,
                )
            } else {
                saveContactDraft(
                    repo = contactRepository,
                    draft = action.draft,
                    editing = editing,
                    photo = action.photo,
                )
            }
            when (result) {
                is ContactSaveResult.Success -> {
                    // repo.save already applied the optimistic update.
                    if (result.photoFailed) _events.tryEmit(ContactDetailEvent.PhotoError)
                    if (result.clearedFieldsIgnored) {
                        _events.tryEmit(ContactDetailEvent.ClearUnsupported)
                    }
                    if (result.additionsFailed) {
                        _events.tryEmit(ContactDetailEvent.AdditionsFailed)
                    }
                }
                ContactSaveResult.Forbidden -> _events.tryEmit(ContactDetailEvent.Forbidden)
                ContactSaveResult.Failed -> _events.tryEmit(ContactDetailEvent.Error)
            }
        }
    }

    /**
     * Runs a connection-request mutation (accept / reject / cancel) for this contact's odinId,
     * emitting [event] on success. The services apply the optimistic list update and refresh, so
     * the detail screen's request/connection status reconciles on the next combine emission.
     */
    private fun handleRequestAction(
        event: ContactDetailEvent,
        action: suspend (OdinId) -> Unit,
    ) {
        val domain = odinId ?: return
        _uiState.update { it.copy(actionInProgress = true) }
        viewModelScope.launch {
            try {
                runCatching { action(OdinId(domain)) }
                    .onSuccess { _events.tryEmit(event) }
                    .onFailure { emitConnectionError(it) }
            } finally {
                _uiState.update { it.copy(actionInProgress = false) }
            }
        }
    }

    private fun handleUnblock() {
        val domain = odinId ?: return
        _uiState.update { it.copy(actionInProgress = true) }
        viewModelScope.launch {
            try {
                runCatching { connectionNetworkProvider.unblock(OdinId(domain)) }
                    .onSuccess {
                        connectionService.refresh()
                        _events.tryEmit(ContactDetailEvent.Unblocked)
                    }
                    .onFailure { emitConnectionError(it) }
            } finally {
                _uiState.update { it.copy(actionInProgress = false) }
            }
        }
    }

    /**
     * The server returns 200 for no-ops and never echoes the new state, so we only refresh
     * after a successful call. A 403 means this app wasn't granted manage-connections
     * permission — surface that distinctly from a generic/transient failure. A withdrawn
     * request (accept raced a since-completed cancel-outgoing on the sender's side) is also
     * distinguished — [ConnectionRequestService.acceptIncomingRequest] already dropped the
     * stale local copy before rethrowing, so we just need the specific message here.
     */
    private fun emitConnectionError(error: Throwable) {
        _events.tryEmit(
            when (error.connectionRequestFailure()) {
                ConnectionRequestFailure.Forbidden -> ContactDetailEvent.ConnectionForbidden
                ConnectionRequestFailure.Withdrawn -> ContactDetailEvent.RequestWithdrawn
                ConnectionRequestFailure.Transient -> ContactDetailEvent.Error
            }
        )
    }

    /** A refusal with [staleCode] means our status was out of date: re-read it rather than show an error. */
    private suspend fun onConnectionActionFailed(
        error: Throwable,
        staleCode: OdinClientErrorCode,
        staleEvent: ContactDetailEvent,
    ) {
        if (error is ClientException && error.errorCode == staleCode) {
            connectionService.refresh()
            _events.tryEmit(staleEvent)
        } else {
            emitConnectionError(error)
        }
    }

    private suspend fun disconnectConnection(odinId: OdinId): Result<Unit> =
        runCatching { connectionNetworkProvider.disconnect(odinId) }
            .onSuccess { connectionService.refresh() }
            .onFailure {
                onConnectionActionFailed(
                    it,
                    OdinClientErrorCode.BlockedConnection,
                    ContactDetailEvent.DisconnectRefusedBlocked(_uiState.value.displayName),
                )
            }

    private suspend fun removeBlockedConnection(odinId: OdinId): Result<Unit> =
        runCatching { connectionNetworkProvider.removeBlockedConnection(odinId) }
            .onSuccess { connectionService.refresh() }
            .onFailure {
                onConnectionActionFailed(it, OdinClientErrorCode.IdentityIsNotBlocked, ContactDetailEvent.NotBlocked)
            }

    private fun handleConfirm() {
        val confirm = _uiState.value.confirm ?: return
        val entry = _uiState.value.entry
        val domain = odinId
        val wasConnected = _uiState.value.isConnected
        val wasBlocked = _uiState.value.isBlocked
        _uiState.update { it.copy(confirm = null, actionInProgress = true) }
        viewModelScope.launch {
            try {
                when (confirm) {
                    ContactDetailConfirm.DELETE -> {
                        if (entry == null) {
                            _events.tryEmit(ContactDetailEvent.Back)
                            return@launch
                        }
                        // Sever first so deleting the entry can't leave its access live.
                        val id = domain?.let(::OdinId)
                        val severed = when {
                            id == null -> null
                            wasConnected -> disconnectConnection(id)
                            wasBlocked -> removeBlockedConnection(id)
                            else -> null
                        }
                        if (severed?.isFailure == true) return@launch
                        // repo.delete does the optimistic remove and restores on failure.
                        val event = try {
                            if (contactRepository.delete(entry.uniqueId)) ContactDetailEvent.DeletedAndBack
                            else ContactDetailEvent.DeleteError
                        } catch (e: ForbiddenException) {
                            ContactDetailEvent.DeleteForbidden
                        }
                        _events.tryEmit(event)
                    }
                    ContactDetailConfirm.BLOCK -> {
                        if (domain != null) {
                            runCatching { connectionNetworkProvider.block(OdinId(domain)) }
                                .onSuccess {
                                    connectionService.refresh()
                                    _events.tryEmit(ContactDetailEvent.Blocked)
                                }
                                .onFailure { emitConnectionError(it) }
                        }
                    }
                    ContactDetailConfirm.DISCONNECT -> when {
                        domain == null -> Unit
                        // Blocked while the dialog was open.
                        wasBlocked -> _events.tryEmit(
                            ContactDetailEvent.DisconnectRefusedBlocked(_uiState.value.displayName),
                        )
                        else -> disconnectConnection(OdinId(domain))
                            .onSuccess { _events.tryEmit(ContactDetailEvent.Disconnected) }
                    }
                    ContactDetailConfirm.REMOVE_BLOCKED -> {
                        if (domain != null) {
                            removeBlockedConnection(OdinId(domain))
                                .onSuccess { _events.tryEmit(ContactDetailEvent.BlockedConnectionRemoved) }
                        }
                    }
                }
            } finally {
                _uiState.update { it.copy(actionInProgress = false) }
            }
        }
    }
}
