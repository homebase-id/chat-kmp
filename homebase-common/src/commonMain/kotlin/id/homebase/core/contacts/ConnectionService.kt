package id.homebase.core.contacts

import kotlinx.coroutines.CancellationException
import id.homebase.core.config.CONTACTS_APP
import id.homebase.core.config.AppConfig
import id.homebase.api.util.compareStringUuId
import id.homebase.api.client.BlockingCircle
import id.homebase.api.client.ClientException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.blockingCircles
import id.homebase.api.client.lostConnection
import id.homebase.api.client.connections.CircleEnrollmentCandidates
import id.homebase.api.client.connections.CircleWithMembers
import id.homebase.api.client.connections.CreateAppCircleRequest
import id.homebase.api.client.connections.EnrollmentResult
import id.homebase.api.client.connections.PendingCircleMember
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.api.client.connections.RedactedIdentityConnectionRegistration
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import co.touchlab.kermit.Logger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** Debounce window for push-driven refreshes — long enough to swallow a fan-out burst, short
 *  enough that the contact-detail / circles UI updates promptly after an external change. */
private const val REFRESH_DEBOUNCE_MS = 300L

/**
 * A review could not be cleared because the contact still holds circles that keep them reviewed.
 * [circles] is the complete set the server named, never just the first one.
 */
class UnreviewBlockedException(
    val circles: List<BlockingCircle>,
    cause: Throwable? = null,
) : RuntimeException("Un-review blocked by ${circles.size} circle(s)", cause)

/** What [ConnectionService.changeAccess] left as it was, and why the first of it was refused. */
class AccessChangeFailure(val circleIds: Set<Uuid>, val cause: Exception)

data class ConnectionState(
    val isLoaded: Boolean,
    val map: Map<OdinId, RedactedIdentityConnectionRegistration>
) {
    fun unsavedConnections(lowercaseSavedDomains: Set<String>): Set<OdinId> =
        map.filter { (odinId, reg) ->
            reg.status == ConnectionStatus.Connected && odinId.domainName !in lowercaseSavedDomains
        }.keys

    fun statusByDomain(): Map<String, ConnectionStatus> =
        map.entries.associate { (odinId, reg) -> odinId.domainName.lowercase() to reg.status }

    fun blockedDomains(): Set<String> =
        map.filterValues { it.status == ConnectionStatus.Blocked }
            .keys.mapTo(mutableSetOf()) { it.domainName.lowercase() }
}

/**
 * Owner circles with their members, fetched alongside the connection map on every
 * [ConnectionService.refresh]. Powers circle-membership reads such as the contact-detail
 * "circles this person is in" list. Persisted by [ConnectionCacheRepository] and hydrated on a
 * cold start, so offline it shows the last-known memberships.
 */
data class CircleMembershipState(
    val isLoaded: Boolean = false,
    val circles: List<CircleWithMembers> = emptyList(),
) {
    fun circle(circleId: String): CircleWithMembers? = circles.firstOrNull { compareStringUuId(it.circle.id, circleId) }

    /** Pending deposits on the circle whose id matches [circleId], never merged into members. */
    fun pendingMembersOf(circleId: String): List<PendingCircleMember> = circle(circleId)?.pendingMembers.orEmpty()

    /** Lowercased member domains of the circle whose id matches [circleId]. */
    fun membersOf(circleId: String): Set<String> =
        circle(circleId)
            ?.members?.map { it.domainName.lowercase() }?.toSet()
            ?: emptySet()

    /** Circle definitions the identity [odinId] is a member of. */
    fun circlesFor(odinId: String): List<RedactedCircleDefinition> {
        val domain = odinId.lowercase()
        return circles
            .filter { cwm -> cwm.members.any { it.domainName.lowercase() == domain } }
            .map { it.circle }
    }
}

class ConnectionService(
    private val provider: ConnectionNetworkProvider,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val cache: ConnectionCacheRepository,
    private val appOf: (appId: Uuid) -> AppClient?,
    internal val isOnline: () -> Boolean,
) {
    // Only the owning app enables, disables or deletes a circle: Contacts' wait for its sign-in.
    fun changesHere(circle: RedactedCircleDefinition): Boolean =
        circle.appId == AppConfig.APP.id || (circle.appId == CONTACTS_APP.id && appOf(CONTACTS_APP.id)?.session?.signedIn == true)

    private val _connections =
        MutableStateFlow(ConnectionState(isLoaded = false, map = emptyMap()))

    val connections: StateFlow<ConnectionState> =
        _connections.asStateFlow()

    private val _circles = MutableStateFlow(CircleMembershipState())
    val circles: StateFlow<CircleMembershipState> = _circles.asStateFlow()

    private val onlineRefresh = OnlineRefresh(scope, isOnline, ::hydrateFromCache, ::refresh)

    // Trailing-debounce for push-driven invalidation (a new connection, ConnectionChanged, CircleDefinitionChanged).
    // Each event reschedules, so a burst (bulk circle edit, or the echo of our own mutation plus the
    // real change) collapses into a single refresh once the events go quiet.
    private val debouncedRefreshJob = MutableStateFlow<Job?>(null)

    // Chat's own circles, and those of an app this version doesn't know, change on Chat's sign-in.
    private suspend fun <T> changeCircle(circleId: String, takesAway: Boolean, change: suspend ConnectionNetworkProvider.() -> T): T {
        // One not loaded yet is read first: on the wrong sign-in its change is refused.
        val circle = _circles.value.circle(circleId) ?: run { refresh(); _circles.value.circle(circleId) }
        val owner = circle?.circle?.appId?.let(appOf) ?: return provider.change()
        return owner.changeCircle(provider, takesAway, change)
    }

    private suspend fun <T> changeCircle(circleId: Uuid, takesAway: Boolean, change: suspend ConnectionNetworkProvider.() -> T) =
        changeCircle(circleId.toHexString(), takesAway, change)

    private suspend fun <T> asContacts(change: suspend ConnectionNetworkProvider.() -> T): T =
        (appOf(CONTACTS_APP.id) ?: throw AppNotSignedIn(CONTACTS_APP.slug)).changeCircle(provider, takesAway = false, change)

    private val connecting = MutableStateFlow<Set<OdinId>>(emptySet())

    /** Runs [call], our own send to or accept of [odinId]: its answer comes after the events for the connection it makes. */
    internal suspend fun <T> connecting(odinId: OdinId, call: suspend () -> T): T {
        connecting.update { it + odinId }
        try {
            return call()
        } finally {
            connecting.update { it - odinId }
        }
    }

    /** Waits out [REFRESH_DEBOUNCE_MS], and a [connecting] still to answer, but not a stalled one. */
    internal suspend fun awaitQuiet() {
        delay(REFRESH_DEBOUNCE_MS)
        withTimeoutOrNull(5.seconds) { connecting.first { it.isEmpty() } }
    }

    /** Coalesces a burst of push events into one refresh [REFRESH_DEBOUNCE_MS] after the last one. */
    private fun scheduleRefresh() {
        val job = scope.launch {
            awaitQuiet()
            refresh()
        }
        debouncedRefreshJob.getAndUpdate { job }?.cancel()
    }

    init {
        // Keep the connected-identity map in sync with websocket events so downstream UI
        // (1:1 connection chips, conversation disclaimers) flips as soon as the server
        // reports an accepted/finalized connection — we don't wait for the next manual
        // refresh or app-foreground event.
        scope.launch {
            eventBus.events.collect { event ->
                // Never do blocking IO inside a SharedFlow collect body: refresh() does
                // HTTP calls that hang on partial connectivity, parking the 11-slot
                // EventBus buffer and cascading to stall the chat Send path.
                when (event) {
                    is BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted -> {
                        scope.launch { showConnected(event.acceptedBy) }
                    }
                    is BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized -> {
                        scope.launch { showConnected(event.identity) }
                    }
                    // When the websocket comes back after an offline window, reconcile
                    // against the server — covers the airplane-mode-off case.
                    is BackendEvent.ConnectionOnline -> onlineRefresh.connected()
                    // Connection/circle state changed somewhere (another device, owner-console,
                    // server-side). These fan out to every session and echo our own mutations, so
                    // a single connection edit or a bulk circle change can arrive as a burst —
                    // collapse them into one re-fetch. refresh() already reloads connections AND
                    // circles, so both event kinds are covered by the same scheduled refresh.
                    is BackendEvent.CircleNetworkEvent.ConnectionChanged -> {
                        Logger.d { "ConnectionChanged: ${event.identity} ${event.change} ${event.circleId ?: ""}" }
                        scheduleRefresh()
                    }
                    is BackendEvent.CircleNetworkEvent.CircleDefinitionChanged -> {
                        Logger.d { "CircleDefinitionChanged: ${event.circleId} ${event.change}" }
                        scheduleRefresh()
                    }
                    // Logout: drop the previous identity's connection map.
                    is BackendEvent.SessionEnded -> reset()
                    else -> {}
                }
            }
        }
    }

    fun start() = onlineRefresh.start()

    /**
     * Logout: cancel any in-flight refresh and drop the connection map back to
     * the not-loaded state, so the next login's [start] re-hydrates from cache
     * and re-fetches. The init eventBus collector is left running (it's
     * app-scoped, single, and gates on the new session's events).
     */
    fun reset() {
        onlineRefresh.reset()
        debouncedRefreshJob.getAndUpdate { null }?.cancel()
        _connections.value = ConnectionState(isLoaded = false, map = emptyMap())
        _circles.value = CircleMembershipState()
    }

    private suspend fun hydrateFromCache() {
        try {
            cache.hydrateCircles()?.let { cached ->
                _circles.update { current ->
                    if (current.isLoaded) current
                    else CircleMembershipState(isLoaded = true, circles = cached)
                }
            }
            val hydrated = cache.hydrateConnections() ?: return
            _connections.update { current ->
                // Cache hydration is a non-authoritative fallback: only apply it if we
                // haven't already loaded fresh data from the network.
                if (current.isLoaded) current
                else ConnectionState(isLoaded = true, map = hydrated.connectionMap)
            }
            Logger.d { "ConnectionService hydrated ${hydrated.connectionMap.size} cached rows" }
        } catch (e: Exception) {
            Logger.w(e) { "ConnectionService cache hydration failed" }
        }
    }

    suspend fun refresh() {
        try {
            coroutineScope {
                Logger.d { "Fetching connected and blocked connections in parallel..." }
                val connectedDeferred = async { provider.getConnected(1000, null) }
                val blockedDeferred = async { provider.getBlocked(1000, null) }
                // Circles ride along on the same refresh. A failure here must not break the
                // connection map, so it is caught independently and leaves prior circles intact.
                val circlesDeferred = async {
                    runCatching { provider.getCirclesWithMembers() }
                        .getOrElse { e ->
                            if (e is CancellationException) throw e
                            Logger.w(e) { "ConnectionService: getCirclesWithMembers failed" }
                            null
                        }
                }
                val connected = connectedDeferred.await()
                val blocked = blockedDeferred.await()
                Logger.d { "Loaded connections ${connected.results.size} connected, ${blocked.results.size} blocked" }
                _connections.value = ConnectionState(
                    isLoaded = true,
                    map = (connected.results + blocked.results).associateBy { it.odinId }
                )
                circlesDeferred.await()?.let { circles ->
                    _circles.value = CircleMembershipState(isLoaded = true, circles = circles)
                    Logger.d {
                        "ConnectionService circles: " +
                            circles.joinToString { "${it.circle.id}(${it.circle.name})=${it.members.size}" }
                    }
                    runCatching { cache.persistCircles(circles) }
                        .onFailure { if (it is CancellationException) throw it else Logger.w(it) { "ConnectionService: circle cache persist failed" } }
                }
                runCatching {
                    cache.persistConnections(
                        connected = connected.results.map { it.odinId },
                        blocked = blocked.results.map { it.odinId },
                    )
                }.onFailure { if (it is CancellationException) throw it else Logger.w(it) { "ConnectionService: cache persist failed" } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e) {
                "ConnectionService.refresh failed: ${e.message}"
            }
            // Leave any previously-loaded or cache-hydrated state in place — clobbering it
            // with an empty map would misleadingly flip every 1:1 chip to "Not connected"
            // on every network hiccup (including airplane mode on a cold start).
        }
    }

    /** Shows [odinId] connected at once, and [reviewed] if we just did; the real registration follows with the refresh. */
    internal suspend fun showConnected(odinId: OdinId, reviewed: Boolean = false) {
        markConnectedOptimistically(odinId, reviewed)
        scheduleRefresh()
    }

    /** Stands in until the refresh brings the server's own. */
    private fun localRegistration(odinId: OdinId, status: ConnectionStatus, reviewedAt: Long? = null) =
        RedactedIdentityConnectionRegistration(
            odinId = odinId,
            status = status,
            accessGrant = null,
            created = 0L,
            lastUpdated = 0L,
            originalContactData = null,
            introducerOdinId = null,
            connectionRequestOrigin = id.homebase.api.client.connections.ConnectionRequestOrigin.None,
            hasVerificationHash = false,
            rku = false,
            reviewedAt = reviewedAt,
        )

    private suspend fun markConnectedOptimistically(odinId: OdinId, reviewed: Boolean) {
        val reviewedAt = if (reviewed) Clock.System.now().toEpochMilliseconds() else null
        _connections.update { current ->
            val known = current.map[odinId]?.takeIf { it.status == ConnectionStatus.Connected }
            val synthesized = known?.copy(reviewedAt = known.reviewedAt ?: reviewedAt) ?: localRegistration(odinId, ConnectionStatus.Connected, reviewedAt)
            ConnectionState(
                isLoaded = true,
                map = current.map + (odinId to synthesized),
            )
        }
        runCatching {
            cache.upsert(odinId, ConnectionCacheRepository.STATUS_CONNECTED)
        }.onFailure {
            if (it is CancellationException) throw it
            Logger.w(it) { "ConnectionService: optimistic cache upsert failed" }
        }
    }

    fun get(odinId: OdinId): RedactedIdentityConnectionRegistration? {
        return _connections.value.map[odinId]
    }

    /** On our own scope: a block once confirmed is carried out, whatever screen asked for it. */
    suspend fun block(odinId: OdinId) = scope.async {
        provider.block(odinId)
        _connections.update { current ->
            val blocked = current.map[odinId]?.copy(status = ConnectionStatus.Blocked)
                ?: localRegistration(odinId, ConnectionStatus.Blocked)
            current.copy(map = current.map + (odinId to blocked))
        }
        runCatching {
            cache.upsert(odinId, ConnectionCacheRepository.STATUS_BLOCKED)
        }.onFailure {
            if (it is CancellationException) throw it
            Logger.w(it) { "ConnectionService: blocked cache upsert failed" }
        }
        scheduleRefresh()
    }.await()

    /**
     * Grant [odinId] membership in [circleId]. May land as a real [CircleWithMembers] entry
     * immediately or as a sealed deposit (`pendingCircleIds` on their `/connections/status`) —
     * the caller decides how to represent that. Refreshes immediately after success so
     * [circles] reflects a landed grant without waiting on the debounced websocket refresh.
     */
    suspend fun addToCircle(circleId: Uuid, odinId: OdinId) {
        changeCircle(circleId, takesAway = false) { addToCircle(circleId, odinId) }
        refresh()
    }

    /**
     * Connections that qualify for one of the Contacts app's circles but are not in it yet; none while Contacts
     * isn't signed in, since an app may ask only about its own circles.
     *
     * Not cached: a candidate stops being one the moment they are enrolled, and a stale list would
     * offer people who are already members.
     */
    suspend fun getContactsEnrollmentCandidates(): List<CircleEnrollmentCandidates> {
        val contacts = appOf(CONTACTS_APP.id)?.takeIf { it.session.ready() } ?: return emptyList()
        return contacts.connections.getEnrollmentCandidates(CONTACTS_APP.id.toString())
    }

    /** Add several identities to [circleId] at once, refreshing so the new members land. */
    suspend fun addManyToCircle(circleId: String, odinIds: List<String>): EnrollmentResult {
        val result = changeCircle(circleId, takesAway = false) { addManyToCircle(circleId, odinIds) }
        refresh()
        return result
    }

    suspend fun createCircle(request: CreateAppCircleRequest): Uuid {
        val id = asContacts { createCircle(request) }
        refresh()
        return id
    }

    suspend fun deleteCircle(circleId: Uuid, removeMembers: Boolean) {
        changeCircle(circleId, takesAway = true) { deleteCircle(circleId, removeMembers) }
        refresh()
    }

    /** Revoke [odinId]'s membership in [circleId] — also drops any still-pending deposit. */
    suspend fun removeFromCircle(circleId: Uuid, odinId: OdinId) {
        changeCircle(circleId, takesAway = true) { removeFromCircle(circleId, odinId) }
        refresh()
    }

    /** Re-reads rather than patching [circles]: older servers returned 200 without persisting. */
    suspend fun setCircleEnabled(circleId: Uuid, enabled: Boolean) {
        changeCircle(circleId, takesAway = !enabled) { if (enabled) enableCircle(circleId) else disableCircle(circleId) }
        refresh()
    }

    /**
     * Record the owner's review of [odinId] and enrol [circleIds], in one server call.
     *
     * Additive and idempotent — nothing is revoked and a circle already held is a no-op, so a
     * failed call is safe to retry whole. An empty [circleIds] is the "chat only" outcome, not a
     * skipped review.
     *
     * Refreshes after, so the stamp and the new memberships land together rather than the state
     * flickering through a half-applied review while the debounced websocket refresh catches up.
     */
    suspend fun reviewConnection(odinId: OdinId, circleIds: List<Uuid> = emptyList()) {
        asContacts { reviewConnection(odinId, circleIds) }
        refresh()
    }

    private fun holdsOrAwaits(odinId: OdinId, circleId: Uuid): Boolean {
        val circle = _circles.value.circle(circleId.toHexString())
        val grant = get(odinId)?.accessGrant
        return circle != null && (odinId in circle.members || circle.pendingMembers.any { it.odinId == odinId }) ||
            grant != null && (circleId in grant.pendingCircleIds || grant.awaitingApps.any { it.circleIdHex == circleId.toHexString() })
    }

    /** In the service's scope, so leaving the screen doesn't stop it halfway. Null when all of it was done. */
    suspend fun changeAccess(odinId: OdinId, add: List<Uuid>, remove: List<Uuid>): AccessChangeFailure? = scope.async {
        val refused = linkedMapOf<Uuid, Exception>()
        suspend fun attempt(circleIds: List<Uuid>, change: suspend () -> Unit): Exception? = try {
            change()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "Changing $odinId's access to $circleIds failed" }
            circleIds.associateWithTo(refused) { e }
            e
        }
        // A registration from the cache never has a stamp, so a missing one is read again.
        if (get(odinId)?.reviewedAt == null) refresh()
        // Someone only their circles counted as reviewed would be New again once out of them, so the stamp comes first.
        val reviewed = get(odinId)?.reviewedAt != null
        val notStamped = if (add.isNotEmpty() || !reviewed) attempt(add) { asContacts { reviewConnection(odinId, add) } } else null
        var stop = notStamped?.takeIf { !reviewed || it.lostConnection() }
        for (circleId in remove) {
            val stopped = stop
            if (stopped != null) refused[circleId] = stopped
            else stop = attempt(listOf(circleId)) { changeCircle(circleId, takesAway = true) { removeFromCircle(circleId, odinId) } }
                ?.takeIf { it.lostConnection() }
        }
        refresh()
        // A call whose answer was lost may still have been carried out.
        val unchanged = refused.filterKeys { holdsOrAwaits(odinId, it) != (it in add) }
        unchanged.values.firstOrNull()?.let { AccessChangeFailure(unchanged.keys, it) }
    }.await()

    /**
     * Clear [odinId]'s review stamp, dropping them back to New.
     *
     * Withdraws the vouching only — every circle and grant they hold survives.
     *
     * @throws UnreviewBlockedException naming every circle standing in the way. The server returns
     *   the whole set in one response, so the caller can list them rather than have the user
     *   discover them one rejection at a time.
     */
    suspend fun clearConnectionReview(odinId: OdinId) {
        try {
            asContacts { clearConnectionReview(odinId) }
        } catch (e: ClientException) {
            if (e.errorCode == OdinClientErrorCode.CannotClearReviewWhilePersonalCircleMember) {
                throw UnreviewBlockedException(e.problem?.blockingCircles().orEmpty(), e)
            }
            throw e
        }
        refresh()
    }

    /**
     * Take [odinId] out of [blocking], the circles a refused [clearConnectionReview] named, then clear the review; in the
     * service's scope, so leaving the screen doesn't stop it halfway.
     *
     * @throws UnreviewBlockedException naming the circles still in the way: a failed removal stops the rest, and the
     *   review is asked to clear anyway.
     */
    suspend fun clearReviewLeavingCircles(odinId: OdinId, blocking: List<BlockingCircle>) = scope.async {
        // Nothing is taken away unless the review can then be cleared.
        if (appOf(CONTACTS_APP.id)?.session?.ready() != true) throw AppNotSignedIn(CONTACTS_APP.slug)
        for (circle in blocking) {
            try {
                val id = Uuid.parse(circle.circleId)
                changeCircle(id, takesAway = true) { removeFromCircle(id, odinId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e) { "Taking $odinId out of ${circle.circleId} before clearing the review failed" }
                break
            }
        }
        try {
            clearConnectionReview(odinId)
        } catch (e: Exception) {
            if (e !is CancellationException) refresh()
            throw e
        }
    }.await()
}
