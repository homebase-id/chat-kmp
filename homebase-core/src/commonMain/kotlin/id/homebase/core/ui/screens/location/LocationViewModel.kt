package id.homebase.core.ui.screens.location

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.livelocation.LiveLocationReceiveStore
import id.homebase.chat.services.livelocation.LiveLocationShareService
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.config.EMERGENCY_LOCATION_CIRCLE_ID
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.config.miniAppOf
import id.homebase.core.contactbook.EmergencyContactService
import id.homebase.core.contactbook.LOCATE_VERIFY_TTL_MS
import id.homebase.core.contactbook.LocateVerifyStatus
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ContactService
import id.homebase.core.contacts.ContactUiModel
import id.homebase.core.contacts.toContactUiModel
import id.homebase.core.location.LocationAppGrant
import id.homebase.core.location.LocationAppNeeds
import id.homebase.core.location.LocationAppPermissions
import id.homebase.core.location.LocationEmergencyShares
import id.homebase.core.location.LocationPreferences
import id.homebase.core.location.emergency.EmergencyLocateService
import id.homebase.core.location.tracking.LocationPointStore
import id.homebase.core.location.tracking.LocationTracker
import id.homebase.core.location.tracking.LocationTrackingCoordinator
import id.homebase.core.privatedrive.LocationPrivateDrive
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.location.devices.LocationDeviceDirectory
import id.homebase.core.ui.screens.location.history.localDayStart
import id.homebase.core.ui.screens.location.history.shiftDay
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "LocationViewModel"

class LocationViewModel(
    private val locationPreferences: LocationPreferences,
    private val locationPermissionViewModel: ExtendPermissionViewModel,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val trackingCoordinator: LocationTrackingCoordinator,
    private val pointStore: LocationPointStore,
    private val uploaderService: LocationTrackUploaderService,
    private val deviceDirectory: LocationDeviceDirectory,
    private val contactRepository: ContactRepository,
    private val connectionService: ConnectionService,
    private val contactService: ContactService,
    private val emergencyContacts: EmergencyContactService,
    private val credentialsManager: CredentialsManager,
    private val receiveStore: LiveLocationReceiveStore,
    private val liveShareService: LiveLocationShareService,
    private val conversationService: ConversationService,
    private val emergencyLocateService: EmergencyLocateService,
    private val authConnectionCoordinator: AuthConnectionCoordinator,
    tracker: LocationTracker,
    private val privateDriveOptIn: PrivateDriveOptIn,
    private val appPermissions: LocationAppPermissions,
    private val emergencyShares: LocationEmergencyShares,
) : ViewModel() {

    /**
     * Whether Location is activated, derived from the mounted-drive state — the
     * cross-device source of truth (a registered drive is mounted by
     * AuthConnectionCoordinator's login pre-mount loop on every device). Replaces the
     * former device-local `activated` preference flag, which could disagree with the
     * registry across devices.
     */
    val isActivated: StateFlow<Boolean> =
        optionalDriveActivation.isActivatedFlow(locationLabeledDrive)
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                optionalDriveActivation.isActivated(locationLabeledDrive),
            )

    private val _uiState = MutableStateFlow(
        LocationUiState(
            trackingAvailable = tracker.isAvailable,
            allowLocationHistory = locationPreferences.allowLocationHistory.value,
            activated = isActivated.value,
            iconVisible = locationPreferences.iconVisible.value,
            mapProvider = locationPreferences.mapProvider.value,
        )
    )
    val uiState: StateFlow<LocationUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<LocationUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LocationUiEvent> = _events.asSharedFlow()

    val locationExtendPermissionViewModel: ExtendPermissionViewModel
        get() = locationPermissionViewModel

    // Synchronous one-shot guard for the auto-activate collector below — see MomentsViewModel.
    private var activationKicked = false

    init {
        addCloseable(locationPermissionViewModel)
        // "Who can locate you" = the members of our emergency-location-access circle. We host this
        // circle on our OWN identity, so its membership is the source of truth — no app-data flag.
        // Reactive: ConnectionService refreshes circle membership on the ConnectionChanged websocket
        // event, so the dashboard updates live when the owner-console grants/revokes the circle.
        viewModelScope.launch {
            // Exclude the logged-in identity: you are never your own emergency contact.
            val self = runCatching { credentialsManager.getActiveDomain() }
                .getOrNull()?.domainName?.lowercase()
            connectionService.circles.collect { circleState ->
                val members = circleState.membersOf(EMERGENCY_LOCATION_CIRCLE_ID)
                    .asSequence()
                    .filterNot { it == self }
                    .map { contactService.resolveByOdinId(OdinId(it)) }
                    .distinctBy { it.odinId }
                    .sortedBy { it.name.lowercase() }
                    .toList()
                // Real and pending come out of the same snapshot, so they cannot disagree about
                // who has converted — the exclusion below is a like-for-like filter, not a race.
                val memberIds = members.map { it.odinId }.toSet()
                val pending = circleState.pendingMembersOf(EMERGENCY_LOCATION_CIRCLE_ID)
                    .asSequence()
                    .map { it.odinId }
                    .filterNot { it.domainName.lowercase() == self }
                    .distinct()
                    .map { contactService.resolveByOdinId(it) }
                    .filterNot { it.odinId in memberIds }
                    .sortedBy { it.name.lowercase() }
                    .toList()
                _uiState.update {
                    it.copy(
                        whoCanLocateMe = members,
                        whoCanLocateMeLoaded = circleState.isLoaded,
                        whoCanLocateMePending = pending,
                    )
                }
            }
        }

        // "Who you can locate" = the contacts carrying our `iCanLocate` app-data flag (set when they
        // designated us via their emergency circle). Reactive so a new designation appears live.
        viewModelScope.launch {
            emergencyContacts.locatable.collect { list ->
                val members = list.orEmpty()
                    .mapNotNull { it.contact.toContactUiModel() }
                    .sortedBy { it.name.lowercase() }
                _uiState.update {
                    it.copy(whoICanLocate = members, whoICanLocateLoaded = list != null)
                }
            }
        }

        viewModelScope.launch {
            emergencyContacts.status.collect { status ->
                _uiState.update { it.copy(whoICanLocateStatus = status) }
            }
        }
        viewModelScope.launch {
            emergencyContacts.staleIds.collect { stale ->
                _uiState.update { it.copy(staleLocatableCount = stale.size) }
            }
        }

        viewModelScope.launch {
            locationPermissionViewModel.permissionsGranted
                .filter { it }
                .collect {
                    if (!activationKicked && !isActivated.value) {
                        activationKicked = true
                        // Auto-activate as soon as the drive is authorized — including the
                        // passive launch-time autoCheck grant. mountDrive registers the drive
                        // (persist=true) and mounts it; the drive appearing in driveStatuses
                        // flips isActivated true. It does not move the user.
                        val initiatedByUser = _uiState.value.setupInitiated
                        optionalDriveActivation.activate(locationLabeledDrive)
                        _uiState.update {
                            it.copy(isCheckingPermissions = false, setupInitiated = false)
                        }
                        if (initiatedByUser) {
                            _events.tryEmit(LocationUiEvent.Activated)
                        }
                    }
                }
        }

        // Resetting setupInitiated on every Dismissed transition (Cancel button, outside-tap,
        // or owner-console cancellation) ensures the next visit to onboarding starts clean.
        viewModelScope.launch {
            locationPermissionViewModel.uiState
                .filter { it is ExtendPermissionUiState.Dismissed }
                .collect {
                    _uiState.update {
                        it.copy(isCheckingPermissions = false, setupInitiated = false)
                    }
                }
        }

        viewModelScope.launch { privateDriveOptIn.signedInAgain.collect { refresh() } }
        // Location signed out or in while the screen is open: its prompt follows.
        viewModelScope.launch { appPermissions.needsSetUp.drop(1).collect { refreshAppStatus() } }
        viewModelScope.launch {
            privateDriveOptIn.state(LocationPrivateDrive).collect { state ->
                _uiState.update { it.copy(privateDrive = state) }
            }
        }
        viewModelScope.launch {
            locationPreferences.allowLocationHistory.collect { enabled ->
                _uiState.update { it.copy(allowLocationHistory = enabled) }
            }
        }
        viewModelScope.launch {
            locationPreferences.disclosureAccepted.collect { accepted ->
                _uiState.update { it.copy(disclosureAccepted = accepted) }
            }
        }
        viewModelScope.launch {
            isActivated.collect { activated ->
                _uiState.update { it.copy(activated = activated) }
            }
        }
        viewModelScope.launch {
            locationPreferences.mapProvider.collect { provider ->
                _uiState.update { it.copy(mapProvider = provider) }
            }
        }
        viewModelScope.launch {
            locationPreferences.iconVisible.collect { visible ->
                _uiState.update { it.copy(iconVisible = visible) }
            }
        }
        viewModelScope.launch {
            pointStore.lastPoint.collect { p ->
                _uiState.update {
                    it.copy(lastFixEpochMs = p?.t, lastFixLat = p?.lat, lastFixLon = p?.lon)
                }
                refreshCounts()
            }
        }
        viewModelScope.launch {
            uploaderService.lastFlushTime.collect { t ->
                _uiState.update { it.copy(lastFlushEpochMs = t) }
                refreshCounts()
            }
        }
        viewModelScope.launch {
            uploaderService.pendingCount.collect { n ->
                _uiState.update { it.copy(pendingUploadCount = n.toInt()) }
            }
        }
        // "Live location sharing" dashboard section: who I'm sharing with (deduped, longest until),
        // who's sharing with me (with age), and whether to show the section/map-link at all. Recomputed
        // on the 30 s ticker so the live entries prune and ages/until stay fresh without a second timer.
        viewModelScope.launch {
            combine(
                liveShareService.recipients,
                receiveStore.positions,
                liveTicker(),
            ) { roster, positions, _ ->
                val now = Clock.System.now().toEpochMilliseconds()

                // Outgoing: one row per identity, longest end-time across overlapping shares.
                val outgoing = roster
                    .filter { it.endTimeMs > now }
                    .groupBy { it.odinId }
                    .map { (id, entries) ->
                        val contact = resolveContact(OdinId(id))
                        OutgoingShareRow(
                            odinId = id,
                            name = contact?.name?.ifEmpty { null } ?: id,
                            untilMs = entries.maxOf { it.endTimeMs },
                        )
                    }
                    .sortedBy { it.name.lowercase() }

                // Incoming: everyone whose last fix we've received, with its age. No staleness
                // cutoff — the server won't flush an evicted point, so we show whatever it gave us
                // and let the age label convey freshness (#1072).
                val incoming = positions.values
                    .map { lp ->
                        val id = lp.senderOdinId.domainName
                        val contact = resolveContact(lp.senderOdinId)
                        IncomingShareRow(
                            odinId = id,
                            name = contact?.name?.ifEmpty { null } ?: id,
                            ageMs = now - lp.receivedAtMs,
                        )
                    }
                    .sortedBy { it.name.lowercase() }

                Triple(outgoing.isNotEmpty() || incoming.isNotEmpty(), outgoing, incoming)
            }.collect { (visible, outgoing, incoming) ->
                _uiState.update {
                    it.copy(
                        liveSharingVisible = visible,
                        outgoingShares = outgoing,
                        incomingShares = incoming,
                    )
                }
            }
        }
    }

    /**
     * Resolve a peer odinId to its display model via the contact repository, or null when the
     * identity isn't a saved contact (the share rows fall back to the raw odinId).
     * Matching is by [OdinId] equality (normalized hash), mirroring ContactService's by-id map.
     */
    private fun resolveContact(odinId: OdinId): ContactUiModel? =
        contactRepository.contacts.value
            .firstOrNull { it.content.odinId?.let(::OdinId) == odinId }
            ?.toContactUiModel()

    private fun liveTicker() = flow {
        while (true) {
            emit(Unit)
            delay(30_000L)
        }
    }

    private var emergencyVerifyJob: Job? = null

    /**
     * Emergency screen visible: an immediate spinner-showing pass, then a silent pass every
     * [LOCATE_VERIFY_TTL_MS] plus one on every offline→online transition (#998). Leaving the
     * screen cancels the loop; a cancelled verify restores its previous value.
     */
    private fun setEmergencyScreenVisible(visible: Boolean) {
        if (visible) {
            if (emergencyVerifyJob?.isActive == true) return
            emergencyVerifyJob = viewModelScope.launch {
                launch {
                    authConnectionCoordinator.isOnline
                        .drop(1)
                        .filter { it }
                        .collect { emergencyContacts.refreshAll() }
                }
                var entryPass = true
                while (true) {
                    emergencyContacts.refreshAll(showSpinner = entryPass)
                    entryPass = false
                    delay(LOCATE_VERIFY_TTL_MS)
                }
            }
        } else {
            emergencyVerifyJob?.cancel()
            emergencyVerifyJob = null
        }
    }

    private var staleReverifyJob: Job? = null

    /** Tile home: reconfirm only the contacts already known to be stale, never the whole list. */
    private fun reverifyStaleLocatable() {
        val stale = emergencyContacts.staleIds.value
        if (stale.isEmpty() || staleReverifyJob?.isActive == true) return
        staleReverifyJob = viewModelScope.launch { emergencyContacts.refreshAll(only = stale) }
    }

    // One sign-in at a time, however often the banner is pressed.
    private var signingIn: Job? = null

    private var namedWaiting: List<OdinId> = emptyList()

    // Once per change of the list, and only those still in the circle.
    private suspend fun nameWaitingContacts() {
        val members = uiState.value.whoCanLocateMe.mapTo(HashSet()) { it.odinId }
        val waiting = emergencyShares.waitingContacts.value.filter { it in members }
        if (waiting.isEmpty() || waiting == namedWaiting) return
        namedWaiting = waiting
        val names = waiting.map { contactService.resolveByOdinId(it).name }
        // Nobody to show it to (a replay-less flow drops it): the next opening tries again.
        if (_events.subscriptionCount.value == 0 || !_events.tryEmit(LocationUiEvent.ContactsNeedUpdate(names))) namedWaiting = emptyList()
    }

    fun onAction(action: LocationUiAction) {
        when (action) {
            LocationUiAction.MakePrivateClicked ->
                privateDriveOptIn.makePrivateUrl(LocationPrivateDrive, locationPermissionViewModel.callbackUrl())
                    ?.let { _events.tryEmit(LocationUiEvent.OpenOwnerConsole(it)) }
            LocationUiAction.GrantAppPermissionsClicked ->
                uiState.value.appPermissionPage?.let { _events.tryEmit(LocationUiEvent.OpenOwnerConsole(it)) }
            LocationUiAction.SignInAgainClicked -> if (signingIn?.isActive != true) signingIn = viewModelScope.launch {
                _uiState.update { it.copy(appSignInFailed = false) }
                privateDriveOptIn.signInAgain(
                    open = { _events.tryEmit(LocationUiEvent.OpenSignIn(it)) },
                    failed = { _uiState.update { it.copy(appSignInFailed = true) } },
                    setUp = if (_uiState.value.appNeeds == LocationAppNeeds.SetUp) listOfNotNull(miniAppOf(LOCATION_APP)) else emptyList(),
                )
            }
            LocationUiAction.SetupClicked -> viewModelScope.launch {
                // Already-granted paths must complete synchronously: the
                // permissionsGranted StateFlow is already `true` on a re-login
                // whose drive grant survived, so the auto-activate collector in
                // init (filter { it }) will never fire again — waiting for it
                // leaves Setup visibly doing nothing (observed on emulator:
                // four taps, dialog stuck at Idle, no navigation).
                when {
                    isActivated.value -> {
                        _events.tryEmit(LocationUiEvent.Activated)
                    }

                    locationPermissionViewModel.permissionsGranted.value -> {
                        optionalDriveActivation.activate(locationLabeledDrive)
                        _events.tryEmit(LocationUiEvent.Activated)
                    }

                    else -> {
                        _uiState.update {
                            it.copy(isCheckingPermissions = true, setupInitiated = true)
                        }
                        locationPermissionViewModel.recheckPermissions()
                    }
                }
            }

            LocationUiAction.DismissOnboardingClicked -> {
                viewModelScope.launch {
                    locationPreferences.setIconVisible(false)
                    _events.tryEmit(LocationUiEvent.CloseOnboarding)
                }
            }

            is LocationUiAction.SetAllowLocationHistory -> {
                viewModelScope.launch {
                    trackingCoordinator.setAllowLocationHistory(action.enabled)
                }
            }

            is LocationUiAction.SetIconVisible -> {
                viewModelScope.launch { locationPreferences.setIconVisible(action.visible) }
            }

            is LocationUiAction.SetMapProvider -> {
                viewModelScope.launch { locationPreferences.setMapProvider(action.provider) }
            }

            is LocationUiAction.StopSharingWith -> {
                viewModelScope.launch { liveShareService.stopAll(OdinId(action.odinId)) }
            }

            LocationUiAction.StopSharingWithEveryone -> {
                viewModelScope.launch { liveShareService.stopAll() }
            }

            is LocationUiAction.SetEmergencyScreenVisible -> setEmergencyScreenVisible(action.visible)

            LocationUiAction.TileHomeVisible -> reverifyStaleLocatable()

            is LocationUiAction.RemoveEmergencyContact -> removeEmergencyContact(action.odinId)

            is LocationUiAction.ConfirmEmergencyLocate -> confirmEmergencyLocate(action)

            // Permission requests are dispatched at the screen level (the
            // PermissionsManager is composition-scoped); the VM only receives
            // status updates via updatePermissionStatus.
            LocationUiAction.RequestWhileInUseClicked,
            LocationUiAction.RequestAlwaysClicked,
            LocationUiAction.OpenSystemSettingsClicked -> Unit
        }
    }

    /**
     * Emergency locate confirm: send the request notice FIRST (durable accountability — the
     * peer is told even if the subsequent read fails, deliberately), then fetch their history
     * over the temporal API into the memory-only store, then navigate to the peer viewer.
     */
    private fun confirmEmergencyLocate(action: LocationUiAction.ConfirmEmergencyLocate) {
        if (_uiState.value.locateSubmitInFlight) return
        val status = _uiState.value.whoICanLocateStatus[action.odinId]
        if (status !is LocateVerifyStatus.Active) return
        _uiState.update { it.copy(locateSubmitInFlight = true) }
        viewModelScope.launch {
            try {
                val peer = OdinId(action.odinId)
                conversationService.sendEmergencyLocateRequest(
                    recipient = peer,
                    explanation = action.explanation,
                    windowHours = action.windowHours,
                    ambush = action.ambush,
                )
                val result = emergencyLocateService.fetch(
                    peer = peer,
                    displayName = action.name,
                    windowMs = action.windowHours * 3_600_000L,
                )
                when (result) {
                    is EmergencyLocateService.FetchResult.Success -> {
                        _events.tryEmit(LocationUiEvent.OpenPeerHistory(action.odinId, action.name))
                        // Some newer hours may be among them: what's shown isn't necessarily their latest.
                        if (result.unopened > 0) _events.tryEmit(LocationUiEvent.LocatePartlyShared(action.name))
                    }
                    EmergencyLocateService.FetchResult.NotSharedYet -> _events.tryEmit(LocationUiEvent.LocateNotSharedYet(action.name))
                    else -> _events.tryEmit(LocationUiEvent.LocateFetchFailed)
                }
            } finally {
                _uiState.update { it.copy(locateSubmitInFlight = false) }
            }
        }
    }

    /** Revoke [odinId]'s emergency-circle grant, real or still-pending — one API call covers
     *  both (revoke also silently drops a still-sealed deposit). */
    private fun removeEmergencyContact(odinId: String) {
        if (odinId in _uiState.value.removingEmergencyContacts) return
        _uiState.update { it.copy(removingEmergencyContacts = it.removingEmergencyContacts + odinId) }
        viewModelScope.launch {
            try {
                connectionService.removeFromCircle(Uuid.parseHex(EMERGENCY_LOCATION_CIRCLE_ID), OdinId(odinId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "removeFromCircle failed for $odinId" }
                _events.tryEmit(LocationUiEvent.EmergencyContactActionFailed)
            } finally {
                _uiState.update { it.copy(removingEmergencyContacts = it.removingEmergencyContacts - odinId) }
            }
        }
    }

    /** Persist the prominent-disclosure consent (Agree in the dialog). */
    fun acceptDisclosure() {
        viewModelScope.launch { locationPreferences.setDisclosureAccepted(true) }
    }

    // One-shot: armed by the screen right before it fires a permission request,
    // consumed when that request resolves to GRANTED. Gating on this flag (rather
    // than "granted && !trackingEnabled") keeps a passive launch-time recheck —
    // which also flips granted false→true — from re-enabling tracking the user
    // deliberately turned off while keeping the permission.
    private var pendingTrackingAutoEnable = false

    fun armTrackingAutoEnableOnGrant() {
        pendingTrackingAutoEnable = true
    }

    /**
     * Latch that the user has tried the background ("always") grant. Set when the Grant button is
     * tapped — not when the result arrives — so a passive launch-time recheck (which also reports
     * "not granted") never pre-empts the first real attempt. Once latched, the Setup row routes to
     * Settings until the grant lands (see [LocationUiState.alwaysRequestAttempted]).
     */
    fun markAlwaysRequested() {
        _uiState.update { it.copy(alwaysRequestAttempted = true) }
    }

    fun updateWhileInUseStatus(granted: Boolean, permanentlyDenied: Boolean) {
        _uiState.update {
            it.copy(whileInUseGranted = granted, whileInUsePermanentlyDenied = permanentlyDenied)
        }
        maybeAutoEnableTracking(granted)
    }

    fun updateAlwaysStatus(granted: Boolean, permanentlyDenied: Boolean) {
        _uiState.update {
            it.copy(
                alwaysGranted = granted,
                alwaysPermanentlyDenied = permanentlyDenied,
                // A successful grant clears the attempt latch so a future revoke starts fresh.
                alwaysRequestAttempted = if (granted) false else it.alwaysRequestAttempted,
            )
        }
        maybeAutoEnableTracking(granted)
    }

    /** Flip tracking on the first time an explicitly-requested grant lands. */
    private fun maybeAutoEnableTracking(granted: Boolean) {
        if (!granted || !pendingTrackingAutoEnable) return
        val state = _uiState.value
        if (!state.trackingAvailable || state.allowLocationHistory) return
        pendingTrackingAutoEnable = false
        viewModelScope.launch { trackingCoordinator.setAllowLocationHistory(true) }
    }

    /** Called on screen entry / resume to refresh DB-backed status numbers. */
    fun refresh() {
        viewModelScope.launch {
            pointStore.refresh()
            refreshCounts()
        }
        refreshAppStatus()
        loadDashboard()
    }

    // One at a time, the latest winning: a sign-in change and the sign-in again after it ask together.
    private var appStatus: Job? = null

    // Also on the way back from the owner page.
    private fun refreshAppStatus() {
        appStatus?.cancel()
        appStatus = viewModelScope.launch {
            val identity = credentialsManager.getActiveCredentials()?.domain ?: return@launch
            val needs = appPermissions.needs()
            val grant = appPermissions.check(identity)
            _uiState.update {
                it.copy(
                    appPermissionPage = (grant as? LocationAppGrant.Missing)?.ownerPage,
                    appNeeds = needs,
                    // A failure to start belonged to the prompt shown then.
                    appSignInFailed = it.appSignInFailed && needs == it.appNeeds,
                    appReady = needs == null && grant == LocationAppGrant.Granted,
                )
            }
            // A process that started on a background wake runs its upkeep once Location is open in the foreground.
            // Also not before its sign-in is read: the upkeep runs on Location's token.
            if (needs != null || !appPermissions.signedIn) return@launch
            // The list the upkeep finds, not the one before it.
            emergencyShares.upkeepIn(viewModelScope).join()
            nameWaitingContacts()
        }
    }

    /** Dashboard data: today's traces (map preview), the device list, and the
     *  members granted emergency location access. */
    fun loadDashboard() {
        viewModelScope.launch {
            val dayStart = localDayStart(Clock.System.now().toEpochMilliseconds())
            val traces = runCatching { deviceDirectory.loadDayTraces(dayStart, shiftDay(dayStart, 1)) }
                .getOrDefault(emptyList())
            val devices = runCatching { deviceDirectory.loadDevices() }
                .getOrDefault(emptyList())

            _uiState.update {
                it.copy(
                    todayTraces = traces,
                    devices = devices,
                )
            }
        }
    }

    private suspend fun refreshCounts() {
        // "Points today" comes from the hour files (+ unflushed remainder), NOT
        // the upload buffer — the buffer drains on upload confirmation, so its
        // row count is the "waiting to upload" number, not the day's history.
        val today = uploaderService.countPointsToday()
        val pending = pointStore.countPendingUpload()
        _uiState.update {
            it.copy(pointsToday = today, pendingUploadCount = pending.toInt())
        }
    }
}
