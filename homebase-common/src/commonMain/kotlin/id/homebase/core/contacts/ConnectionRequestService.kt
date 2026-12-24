@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package id.homebase.core.contacts

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.connections.AcceptConnectionRequestV2
import id.homebase.api.client.connections.AutoConnectOutcome
import id.homebase.api.client.connections.ConnectionRequestResult
import id.homebase.api.client.connections.ConnectionRequestProvider
import id.homebase.api.client.connections.IncomingConnectionRequestResponse
import id.homebase.api.client.connections.OutgoingConnectionRequestResponse
import id.homebase.api.client.connections.SendReviewedConnectionRequest
import kotlin.uuid.Uuid
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

class ConnectionRequestService(
    private val connectionRequestProvider: ConnectionRequestProvider,
    private val contactInfo: ContactInfoGateway,
    private val connectionService: ConnectionService,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val cache: ConnectionCacheRepository,
    // Contacts' sign-in, the only one its requests go on.
    private val contactsSignIn: StateFlow<String?>,
) {
    private val _incomingRequests =
        MutableStateFlow<List<IncomingConnectionRequestUiModel>>(emptyList())
    private val _outgoingRequests =
        MutableStateFlow<List<OutgoingConnectionRequestUiModel>>(emptyList())
    private val _isLoaded = MutableStateFlow(false)

    val incomingRequests: StateFlow<List<IncomingConnectionRequestUiModel>> =
        _incomingRequests.asStateFlow()
    val outgoingRequests: StateFlow<List<OutgoingConnectionRequestUiModel>> =
        _outgoingRequests.asStateFlow()

    /** True once we've loaded pending-request data (either from the cache or from the
     *  network). Consumers combine this with [ConnectionService.connections]'s isLoaded
     *  flag to decide whether to show "Unknown" vs. "Not connected" in the UI. */
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    // One-shot — prevents the AppModule preload and the ConversationListViewModel
    // init from each running hydrate+refresh on cold boot. WS-reconnect refreshes
    // go through the BackendEvent.ConnectionOnline handler in init (calls
    // launchRefresh() below), not through start() — this flag does not block them.
    private var started = false

    // Coalesces the two automatic refresh triggers (start()'s post-hydrate path
    // and BackendEvent.ConnectionOnline). On cold boot they fire ~ms apart and
    // would otherwise both launch the same incoming + outgoing HTTP fetches.
    // Direct refresh() calls bypass this guard so they always re-fetch.
    private var refreshJob: Job? = null

    // What one session starts, cancelled at logout.
    private val session = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    private val settling = MutableStateFlow<Map<OdinId, Job>>(emptyMap())

    /**
     * Shows [odinId] connected at once, then syncs their contact and refreshes the requests once it's quiet after
     * the last call for them: one new connection arrives as our own answer and up to two events, the first of them
     * before the server is done.
     */
    private fun newlyConnected(odinId: OdinId, madeHere: Boolean = false): Job = session.launch {
        // Its cache row replaces the request's: there is one per person.
        connectionService.showConnected(odinId, reviewed = madeHere)
        _outgoingRequests.update { current -> current.filterNot { it.recipientOdinId == odinId } }
        _incomingRequests.update { current -> current.filterNot { it.senderOdinId == odinId } }
        val job = session.launch {
            connectionService.awaitQuiet()
            // Connected now: their profile is ours to read. Before the lists, which can be slow.
            contactInfo.resync(odinId)
            refresh()
        }
        settling.getAndUpdate { it + (odinId to job) }[odinId]?.cancel()
        job.invokeOnCompletion { settling.update { if (it[odinId] === job) it - odinId else it } }
    }

    private fun launchRefresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = session.launch { refresh() }
    }

    fun start() {
        if (started) return
        started = true
        session.launch {
            hydrateFromCache()
            launchRefresh()
        }
    }

    private fun reset() {
        session.coroutineContext.cancelChildren()
        started = false
        _incomingRequests.value = emptyList()
        _outgoingRequests.value = emptyList()
        _isLoaded.value = false
    }

    init {
        val atStart = contactsSignIn.value
        scope.launch { contactsSignIn.dropWhile { it == atStart }.filterNotNull().collect { launchRefresh() } }
        // Undispatched, so a replayed SessionEnded is handled before anyone can call start().
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            eventBus.events.collect { event ->
                // Never do blocking IO inside a SharedFlow collect body: on partial
                // connectivity `refresh()` hangs in an HTTP call, which parks the
                // 11-slot EventBus buffer and cascades to stall the chat Send path
                // (OutboxSync.tryEnqueue emits ItemEnqueued on the same bus).
                when (event) {
                    is BackendEvent.CircleNetworkEvent.ConnectionRequestReceived -> {
                        session.launch {
                            markIncomingOptimistically(event.sender)
                            refresh()
                        }
                    }
                    is BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted -> {
                        newlyConnected(event.acceptedBy)
                    }
                    is BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized -> {
                        newlyConnected(event.identity)
                    }
                    is BackendEvent.ConnectionOnline -> launchRefresh()
                    is BackendEvent.SessionEnded -> reset()
                    else -> {}
                }
            }
        }
    }

    private suspend fun hydrateFromCache() {
        try {
            val cachedIncoming = cache.hydrateIncomingRequests()
            val cachedOutgoing = cache.hydrateOutgoingRequests()
            if (cachedIncoming == null && cachedOutgoing == null) return
            cachedIncoming?.let { incoming ->
                if (_incomingRequests.value.isEmpty()) _incomingRequests.value = incoming
            }
            cachedOutgoing?.let { outgoing ->
                if (_outgoingRequests.value.isEmpty()) _outgoingRequests.value = outgoing
            }
            _isLoaded.value = true
            Logger.d(tag = "ConnectionRequestService") {
                "hydrated cache incoming=${cachedIncoming?.size ?: 0} outgoing=${cachedOutgoing?.size ?: 0}"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "ConnectionRequestService: cache hydration failed" }
        }
    }

    private suspend fun refresh() {
        if (contactsSignIn.value == null) return
        val incoming = fetchIncomingRequests()
        val outgoing = fetchOutgoingRequests()
        val incomingOk = incoming != null
        val outgoingOk = outgoing != null
        Logger.d(tag = "ConnectionRequestService") {
            "refresh loaded incoming=${incoming?.size} outgoing=${outgoing?.size} " +
                    "outgoingRecipients=${outgoing?.map { it.recipientOdinId }}"
        }
        if (incoming != null) {
            _incomingRequests.update { incoming }
            runCatching {
                cache.persistIncomingRequests(incoming.map { it.senderOdinId })
            }.onFailure { Logger.w(it) { "ConnectionRequestService: cache persist incoming failed" } }
        }
        if (outgoing != null) {
            _outgoingRequests.update { outgoing }
            runCatching {
                cache.persistOutgoingRequests(outgoing.map { it.recipientOdinId })
            }.onFailure { Logger.w(it) { "ConnectionRequestService: cache persist outgoing failed" } }
        }
        if (incomingOk || outgoingOk) _isLoaded.value = true
    }

    /** Returns null on network failure so we don't clobber StateFlow/cache with empty lists
     *  when the user is offline. */
    suspend fun fetchIncomingRequests(): List<IncomingConnectionRequestUiModel>? {
        return try {
            val incomingRequests = connectionRequestProvider.getIncomingRequests(
                pageNumber = 1,
                pageSize = 1000
            )

            incomingRequests.results.map { mapToIncomingModel(it) }

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "Failed to fetch incoming requests" }
            null
        }
    }

    suspend fun fetchOutgoingRequests(): List<OutgoingConnectionRequestUiModel>? {
        return try {
            //TODO: Paging
            val outgoing = connectionRequestProvider.getOutgoingRequests(
                pageNumber = 1,
                pageSize = 1000
            )

            outgoing.results.map { mapToOutgoingModel(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "Failed to fetch outgoing requests" }
            null
        }
    }

    /**
     * The one send path. The server may fully establish the ICR in a single round trip (if the
     * recipient auto-accepts), and records the send as our review of [recipient]. Applies the
     * local side effects for each outcome so the UI updates immediately:
     *  - Connected / AcceptedFromExistingIncoming: see [newlyConnected].
     *  - AlreadyConnected: refresh connected-identity list.
     *  - PendingManualApproval / OutgoingRequestAlreadyExists / DuplicateIntroductoryRequest:
     *    show the outgoing request optimistically. The review lands when they accept; the
     *    ConnectionRequestAccepted event refreshes it then.
     *  - All other outcomes: no local state change — the caller decides how to surface them.
     */
    suspend fun sendReviewed(
        recipient: OdinId,
        message: String?,
        circleIds: List<Uuid>,
    ): ConnectionRequestResult = connectionService.connecting(recipient) { send(recipient, message, circleIds) }

    private suspend fun send(recipient: OdinId, message: String?, circleIds: List<Uuid>): ConnectionRequestResult {
        val result = try {
            connectionRequestProvider.sendReviewed(
                SendReviewedConnectionRequest(
                    recipient = recipient,
                    message = message,
                    circleIds = circleIds,
                )
            )
        } catch (e: ForbiddenException) {
            // With no circles named, a 403 is about the app's own permissions, not a circle.
            if (circleIds.isEmpty()) throw e
            throw CirclesRefusedException(RefusedCircles.NotGrantable, e)
        } catch (e: ClientException) {
            if (e.errorCode != OdinClientErrorCode.CircleNotFound) throw e
            throw CirclesRefusedException(RefusedCircles.NotFound, e)
        }
        when (result.outcome) {
            AutoConnectOutcome.Connected,
            AutoConnectOutcome.AcceptedFromExistingIncoming -> newlyConnected(recipient, madeHere = true).join()
            AutoConnectOutcome.AlreadyConnected -> {
                connectionService.refresh()
                // No transition: their photo is no more suspect than a second ago.
                contactInfo.syncContactRecord(recipient)
            }
            AutoConnectOutcome.PendingManualApproval -> {
                markOutgoingOptimistically(recipient)
                refresh()
                // Save contact so they appear in the contact list immediately.
                contactInfo.resync(recipient)
            }
            AutoConnectOutcome.OutgoingRequestAlreadyExists,
            AutoConnectOutcome.DuplicateIntroductoryRequest -> {
                markOutgoingOptimistically(recipient)
                refresh()
            }
            AutoConnectOutcome.Blocked,
            AutoConnectOutcome.RecipientUnreachable,
            AutoConnectOutcome.RecipientRejected,
            AutoConnectOutcome.RecipientIdentityNotConfigured,
            AutoConnectOutcome.RecipientRequiresUpgrade,
            AutoConnectOutcome.SenderRequiresUpgrade,
            AutoConnectOutcome.InvalidRequest,
            AutoConnectOutcome.Failed,
            AutoConnectOutcome.Unknown -> Unit
        }
        return result
    }

    /**
     * Accepts an incoming connection request and shows the sender connected at once ([newlyConnected]).
     *
     * If the sender already withdrew the request (cancel-outgoing's best-effort remote
     * withdrawal beat us here — see [ConnectionRequestProvider.cancelOutgoingRequest]), the
     * accept call fails with [OdinClientErrorCode.IncomingRequestNotFound]. That's authoritative:
     * drop our stale copy too so it doesn't linger in the UI, then rethrow so the caller can show
     * a specific "this request was withdrawn" message instead of a generic failure.
     */
    suspend fun acceptIncomingRequest(
        senderId: OdinId,
        circleIds: List<Uuid> = emptyList()
    ) = connectionService.connecting(senderId) { accept(senderId, circleIds) }

    private suspend fun accept(senderId: OdinId, circleIds: List<Uuid>) {
        try {
            connectionRequestProvider.acceptIncomingRequest(
                senderId,
                AcceptConnectionRequestV2(circleIds)
            )
        } catch (e: ClientException) {
            if (e.errorCode == OdinClientErrorCode.IncomingRequestNotFound) {
                removeFromIncoming(senderId)
                refresh()
            }
            throw e
        }
        newlyConnected(senderId, madeHere = true).join()
    }

    /**
     * Rejects (declines) an incoming connection request and drops it from the pending list. The
     * sender isn't notified; the request simply disappears. The local copy is dropped only once the
     * server delete succeeds, then refreshes to reconcile.
     */
    suspend fun rejectIncomingRequest(senderId: OdinId) {
        connectionRequestProvider.rejectIncomingRequest(senderId)
        removeFromIncoming(senderId)
        refresh()
    }

    /**
     * Cancels (withdraws) an outgoing connection request we previously sent and drops it from the
     * pending list once the server delete succeeds, then refreshes to reconcile.
     */
    suspend fun cancelOutgoingRequest(recipientId: OdinId) {
        connectionRequestProvider.cancelOutgoingRequest(recipientId)
        removeFromOutgoing(recipientId)
        refresh()
    }

    private suspend fun markIncomingOptimistically(sender: OdinId) {
        _incomingRequests.update { current ->
            if (current.any { it.senderOdinId == sender }) current
            else current + IncomingConnectionRequestUiModel(
                senderName = "TODO $sender",
                senderOdinId = sender,
                receivedTimestampMilliseconds = UnixTimeUtc(
                    Clock.System.now().toEpochMilliseconds()
                ),
            )
        }
        runCatching {
            cache.upsert(sender, ConnectionCacheRepository.STATUS_INCOMING_PENDING)
        }.onFailure { Logger.w(it) { "ConnectionRequestService: cache upsert incoming failed" } }
    }

    private suspend fun markOutgoingOptimistically(recipient: OdinId) {
        _outgoingRequests.update { current ->
            if (current.any { it.recipientOdinId == recipient }) current
            else current + OutgoingConnectionRequestUiModel(
                recipientName = "TODO ${recipient.domainName}",
                recipientOdinId = recipient,
                message = null,
                introducerOdinId = null,
                receivedTimestampMilliseconds = UnixTimeUtc(
                    Clock.System.now().toEpochMilliseconds()
                ),
            )
        }
        runCatching {
            cache.upsert(recipient, ConnectionCacheRepository.STATUS_OUTGOING_PENDING)
        }.onFailure { Logger.w(it) { "ConnectionRequestService: cache upsert outgoing failed" } }
    }

    private suspend fun removeFromIncoming(sender: OdinId) {
        _incomingRequests.update { current -> current.filterNot { it.senderOdinId == sender } }
        runCatching { cache.remove(sender) }
            .onFailure { Logger.w(it) { "ConnectionRequestService: cache remove incoming failed" } }
    }

    private suspend fun removeFromOutgoing(recipient: OdinId) {
        _outgoingRequests.update { current -> current.filterNot { it.recipientOdinId == recipient } }
        runCatching { cache.remove(recipient) }
            .onFailure { Logger.w(it) { "ConnectionRequestService: cache remove outgoing failed" } }
    }

    fun mapToIncomingModel(serverResponse: IncomingConnectionRequestResponse): IncomingConnectionRequestUiModel {
        val ui =
            IncomingConnectionRequestUiModel(
                senderName = "TODO " + serverResponse.senderOdinId,
                senderOdinId = serverResponse.senderOdinId,
                receivedTimestampMilliseconds = UnixTimeUtc(serverResponse.receivedTimestampMilliseconds),
            )

        return ui
    }

    fun mapToOutgoingModel(serverResponse: OutgoingConnectionRequestResponse): OutgoingConnectionRequestUiModel {
        val ui =
            OutgoingConnectionRequestUiModel(
                recipientName = "TODO " + serverResponse.recipient.domainName,
                recipientOdinId = serverResponse.recipient,
                message = serverResponse.message,
                introducerOdinId = serverResponse.introducerOdinId,
                receivedTimestampMilliseconds = UnixTimeUtc(serverResponse.receivedTimestampMilliseconds),
//                contactData = TODO(),
//                senderOdinId = TODO(),
//                circleIds = TODO(),
//                connectionRequestOrigin = TODO(),
            )

        return ui
    }

}

enum class RefusedCircles { NotGrantable, NotFound }

/** Nothing was sent; the chosen circles need changing before trying again. */
class CirclesRefusedException(val reason: RefusedCircles, cause: Throwable) : Exception(cause)
