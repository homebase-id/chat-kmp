package id.homebase.core.ui.screens.location

import id.homebase.api.sync.onceRead
import id.homebase.core.config.LOCATION_MINI_APP
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.common.OdinId
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.livelocation.LiveLocationReceiveStore
import id.homebase.chat.services.livelocation.LiveLocationShareService
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.config.EMERGENCY_LOCATION_CIRCLE_ID
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.contactbook.EmergencyContactService
import id.homebase.core.contactbook.LOCATE_VERIFY_TTL_MS
import id.homebase.core.contactbook.LocateVerifyStatus
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ContactService
import id.homebase.core.contacts.ContactUiModel
import id.homebase.core.contacts.toContactUiModel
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
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.core.ui.screens.nudge.NudgeSnooze
import id.homebase.core.ui.screens.privatedrive.AppSetUp

private const val TAG = "LocationViewModel"

class LocationViewModel(
    private val locationPreferences: LocationPreferences,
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
    val setUp: AppSetUp,
    val gate: MiniAppGate,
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

    private val makePrivateSnooze = NudgeSnooze("location_make_private")
    // A refresh that read the snooze before Later was saved mustn't bring the nudge back.
    private var makePrivateLaterTapped = false

    private val _events = MutableSharedFlow<LocationUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LocationUiEvent> = _events.asSharedFlow()

    init {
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
                _uiState.update { it.copy(staleLocatableIds = stale) }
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
            gate.firstSync(optionalDriveActivation.firstSync(locationLabeledDrive).onceRead { readDashboard(); refreshCounts() })
                .collect { firstSync -> _uiState.update { it.copy(firstSync = firstSync) } }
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

    /** Tile home: reconfirm only the contacts it flags (stale or broken), never the whole list. */
    private fun reverifyStaleLocatable() {
        val flagged = emergencyContacts.staleIds.value +
            emergencyContacts.status.value.filterValues { it is LocateVerifyStatus.Broken }.keys
        if (flagged.isEmpty() || staleReverifyJob?.isActive == true) return
        staleReverifyJob = viewModelScope.launch { emergencyContacts.refreshAll(only = flagged) }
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
                privateDriveOptIn.makePrivateUrl(LocationPrivateDrive, gate.grant.config.callbackUrl())
                    ?.let { _events.tryEmit(LocationUiEvent.OpenOwnerConsole(it)) }
            LocationUiAction.MakePrivateLaterClicked -> {
                makePrivateLaterTapped = true
                _uiState.update { it.copy(makePrivateSnoozed = true) }
                viewModelScope.launch {
                    credentialsManager.getActiveDomain()?.let { makePrivateSnooze.remindLater(it.domainName) }
                }
            }
            LocationUiAction.SignInAgainClicked -> if (signingIn?.isActive != true) signingIn = viewModelScope.launch {
                _uiState.update { it.copy(appSignInFailed = false) }
                privateDriveOptIn.signInAgain(
                    open = { _events.tryEmit(LocationUiEvent.OpenSignIn(it)) },
                    failed = { _uiState.update { it.copy(appSignInFailed = true) } },
                    setUp = LOCATION_MINI_APP.takeIf { _uiState.value.appNeeds == LocationAppNeeds.SetUp },
                )
            }
            LocationUiAction.DismissOnboardingClicked -> {
                gate.dismissed()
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

            LocationUiAction.SyncAgainClicked -> gate.syncAgain()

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
                emergencyShares.removeContact(OdinId(odinId))
                connectionService.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "removeFromCircle failed for $odinId" }
                _events.tryEmit(LocationUiEvent.EmergencyContactRemoveFailed(contactService.resolveByOdinId(OdinId(odinId)).name))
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
                permissionsChecked = true,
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
            val credentials = credentialsManager.getActiveCredentials()
            // The home waits for this local half only; the drive key's half can wait on the network.
            val setUp = credentials != null && appPermissions.needsSetUpNow()
            val snoozed = credentials == null || makePrivateSnooze.isSnoozed(credentials.domain.domainName)
            _uiState.update {
                it.copy(
                    appStatusChecked = true,
                    appNeeds = if (setUp) LocationAppNeeds.SetUp else it.appNeeds,
                    appSignInFailed = it.appSignInFailed && (!setUp || it.appNeeds == LocationAppNeeds.SetUp),
                    appReady = it.appReady && !setUp,
                    makePrivateSnoozed = snoozed || makePrivateLaterTapped,
                )
            }
            if (credentials == null) return@launch
            val needs = appPermissions.needs()
            _uiState.update {
                it.copy(
                    appNeeds = needs,
                    // A failure to start belonged to the prompt shown then.
                    appSignInFailed = it.appSignInFailed && needs == it.appNeeds,
                    appReady = needs == null,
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
        viewModelScope.launch { readDashboard() }
    }

    private suspend fun readDashboard() {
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
