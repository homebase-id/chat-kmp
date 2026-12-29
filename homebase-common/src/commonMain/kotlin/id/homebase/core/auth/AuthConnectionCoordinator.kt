package id.homebase.core.auth

import androidx.compose.runtime.Immutable
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerWebSocketManager
import id.homebase.api.client.websockets.OdinWebSocketClient
import id.homebase.api.client.websockets.ChatSocketApp
import id.homebase.api.client.websockets.HandshakeGrants
import id.homebase.api.client.websockets.SocketApp
import id.homebase.api.youauth.AppDrives
import kotlinx.coroutines.CancellationException
import id.homebase.api.client.FailureKind
import kotlinx.coroutines.flow.dropWhile
import id.homebase.api.youauth.AppClient
import id.homebase.api.client.websockets.SocketAppSet
import id.homebase.api.client.websockets.isWebSocketUpgradeUnauthorized
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.diagnostics.BgTrace
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.driveGrants
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.config.AppConfig
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.mandatorySyncDrives
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.avatars.AppConnectionStatus
import id.homebase.core.session.IdentitySessionScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import org.koin.core.qualifier.named

/** Koin name of [AuthConnectionCoordinator.isOnline] on its own, so a view can watch it without the coordinator. */
val ServerOnlineQualifier = named("serverOnline")

class AuthConnectionCoordinator(
    private val credentialsManager: CredentialsManager,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val youAuthFlowManager: YouAuthFlowManager,
    private val driveSyncManager: DriveSyncManager,
    private val outboxSync: OutboxSync,
    private val eventBus: EventBus,
    private val databaseManager: DatabaseManager,
    private val driveRegistry: DriveRegistry,
    private val peerWebSocketManager: PeerWebSocketManager,
    // Lifetime of every per-identity object in the graph. Opened on the authenticated
    // transition below, closed on logout — so signing out destroys that state rather than
    // resetting it, and a stale identity cannot survive into the next session.
    private val identitySession: IdentitySessionScope,
    private val onPostAuthenticated: () -> Unit = {},
    /**
     * Active location-tracking profile label for the #1109 background-transition line, or null when
     * unknown/none. Injected as a lambda (wired in AppModule to LocationTrackingCoordinator) so this
     * auth layer stays decoupled from the location module. Default `{ null }` keeps it optional.
     */
    private val locationProfileLabel: () -> String? = { null },
    /**
     * Whether this platform has a push + background-worker fallback for sync while backgrounded
     * (FCM/APNs → WorkManager/BGTask HTTP sync) — wired in AppModule to
     * [PlatformInfo.supportsBackgroundWake] (true on Android/iOS, false on Desktop/Web). When true,
     * the notify WS is closed while backgrounded (#1108) and reconnected on foreground; when false
     * (no push path) the WS is kept connected regardless of foreground state. Default false = keep
     * the WS (fail safe for a platform that forgets to wire this).
     */
    private val backgroundSyncViaPush: Boolean = false,
    // Each signed-in app's drives go on its own sign-in: its sync, its grants and its place on the socket.
    private val appDrives: AppDrives = AppDrives(),
    // Gives up this app's grants on the mini apps' drives, as a read of the grants does itself.
    private val trimGrants: (PermissionContext) -> Unit = {},
    /**
     * Initial value of [headless]. True only on platforms that can cold-wake the
     * process in the background (see [PlatformInfo.supportsBackgroundWake]); those
     * defer foreground-only work until [promoteToForeground]. Defaults to false so
     * a platform that forgets to wire [promoteToForeground] fails open (connects on
     * Authenticated) rather than fail closed (hangs on "syncing").
     */
    startsHeadless: Boolean = false,
) {
    // SupervisorJob so one child's failure doesn't cancel its siblings, plus a
    // top-level handler so an *uncaught* exception in any child (notably a transient
    // SQLITE_BUSY in a DB-writing coroutine) is logged instead of escaping to the
    // platform's uncaught handler and cancelling this whole scope. The WebSocket
    // client runs on this same scope; a plain-Job scope previously meant one such
    // throw tore down the reconnect loop and left the app permanently offline.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            Logger.e(throwable = e, tag = "AuthLifecycle") {
                "AuthCC: uncaught exception in coordinator scope (isolated, not fatal): ${e.message}"
            }
        }
    )
    @Volatile
    private var wsClient: OdinWebSocketClient? = null

    private val wsHolds = WebSocketHolds()

    // #1349 dead-token detection. The server rejects the notify-WS upgrade with 401 once this
    // device's app registration is revoked, but the reconnect loop treats that like any other
    // drop and retries every 5s forever, leaving authState == Authenticated with no way out.
    // Count only CONSECUTIVE upgrade-401s: a successful connect or any other failure resets, so
    // a one-off 401 (server hiccup, clock skew, token-refresh race) can never reach the
    // threshold. Corroboration is DEAD_TOKEN_THRESHOLD separate server responses that each
    // specifically said 401 to this token.
    @Volatile
    private var consecutiveUpgradeAuthFailures = 0

    // logout() has no internal in-flight guard and wipes the DB, so two concurrent callers would
    // each run a full wipe. 401s keep arriving during the ~seconds logout takes; this latches.
    @Volatile
    private var deadTokenLogoutStarted = false

    // #1109 background-transition tracking: the last foreground/background state we logged and when,
    // so setForeground() can emit the duration of the window that just ended. Seeded foreground=true
    // at process start (the app opens in the foreground); lastTransitionAtMs anchors the first window.
    // Also read on the socket's dispatch thread.
    @Volatile
    private var currentForeground: Boolean = true
    private var lastTransitionAtMs: Long = UnixTimeUtc().milliseconds

    // Peer (owner-hosted) drives mounted this session, alias -> (owner, drive). Lets [unmountDrive]
    // tear down the right per-owner peer websocket given only a driveId. Guarded by [peerOwnersMutex]
    // because mounts arrive from both the Authenticated branch and the registry observer coroutine.
    private val peerDriveOwners = mutableMapOf<Uuid, Pair<OdinId, TargetDrive>>()
    private val peerOwnersMutex = kotlinx.coroutines.sync.Mutex()

    // Serializes the compound WS lifecycle transitions that close+rebuild [wsClient] — the #1108
    // background close/reconnect ([applyWsHold]) and the drive-subscription reconnect
    // ([reconnectWebSocket]) — so a foreground/background toggle can't interleave a drive-mount
    // reconnect and leave two clients or a half-torn-down one. connect() is called WHILE holding
    // this lock and must never take it itself (it doesn't) to avoid re-entrant deadlock.
    private val wsLifecycleMutex = kotlinx.coroutines.sync.Mutex()

    private var authToken: String? = null

    // Coalesces bursts of mountDrive/unmountDrive calls into a single WebSocket reconnect.
    // [OdinWebSocketClient] freezes its drive-subscription list at construction time, so we
    // have to close and reopen the socket to pick up a registry change mid-session. If a user
    // activates two add-ons back-to-back, we want one reconnect, not two.
    private val refreshWsSubscription = DebouncedAction(scope, REFRESH_DEBOUNCE_MS) {
        reconnectWebSocket()
    }

    private val _connectionState = MutableStateFlow(AuthConnectionState())
    val connectionState: StateFlow<AuthConnectionState> = _connectionState.asStateFlow()

    private val _loginMount = MutableStateFlow(LoginMount.Idle)

    /** Where this session's login pre-mount of the registered drives is. */
    val loginMount: StateFlow<LoginMount> = _loginMount.asStateFlow()

    // region Headless mode — FCM-cold-wake suppression of foreground-only work.
    //
    // On Android (and iOS) the process is woken for FCM data messages before
    // the user is looking at the UI. Application init + Koin spin-up means
    // [onAuthStateChanged] still fires Authenticated, but for a headless
    // wake-up we should NOT open the WebSocket, run [onPostAuthenticated]'s
    // UI preload, start the registry observer, or load the profile.
    // [BackgroundSyncOrchestrator.syncIfAuthenticated] only needs the
    // drive mounts and registry bootstrap to do its QueryBatch.
    //
    // [headless] starts true ONLY on background-wake-capable platforms
    // (Android/iOS — see [startsHeadless] / [PlatformInfo.supportsBackgroundWake]);
    // Desktop and Web start false and connect on Authenticated directly. On the
    // headless platforms, the first foreground entry point
    // ([MainActivity.onCreate] on Android, `MainViewController()` on iOS) calls
    // [promoteToForeground], which flips the flag and replays the deferred work if
    // Authenticated already fired during the headless window. If Authenticated
    // hasn't fired yet, the next Authenticated observes !headless and runs the full
    // sequence.
    @Volatile private var headless: Boolean = startsHeadless

    /**
     * Captured drives from the Authenticated branch's bootstrap step, so
     * [promoteToForeground] can replay [connect]/[driveRegistry.start] with
     * the same drive list the headless Authenticated branch already
     * mounted. Null until the first Authenticated lands.
     */
    @Volatile private var lastAuthenticatedDrives: List<LabeledDrive>? = null

    /**
     * Gates [onPostAuthenticated] to exactly once per authenticated session. The headless
     * session-restore race could otherwise DROP it: the foreground call (below) is skipped
     * while headless, and [promoteToForeground] bails when it fires mid-bootstrap with
     * [lastAuthenticatedDrives] still null — so VaultStream/StickerStream/etc. are never
     * started and their screens spin forever. All call sites go through
     * [runPostAuthenticatedOnce]; reset on Unauthenticated so the next login re-runs it.
     */
    @Volatile private var postAuthenticatedRan = false
    private val postAuthGate = kotlinx.coroutines.sync.Mutex()

    /**
     * Normalized (lowercased, hyphen-stripped) ids of the drives this app token can READ,
     * resolved from the security context on each Authenticated transition. Null when unknown
     * (security-context fetch failed or timed out) — in that case [retainGrantedDrives] does not
     * filter, so a transient fetch failure degrades to the pre-existing behaviour rather than
     * hiding drives.
     */
    @Volatile private var grantedDriveIds: Set<String>? = null

    // The grant state is one session's: a sign-out starts the next, and what was scheduled or handed over for the one
    // before writes nothing into it. Written under [grantState].
    @Volatile private var grantSession = 0
    private val grantState = SynchronizedObject()

    // Background grant-refresh + prune; cancel-and-relaunched by the next one.
    private val grantReconcileJob = atomic<Job?>(null)

    // What the last handshake's reconcile that ran to its end started from; null before any this session.
    @Volatile private var reconciledHandshake: ReconciledHandshake? = null
    // Background registry reconcile — the server half of the deferred bootstrap.
    private var registryReconcileJob: Job? = null
    // endregion

    /**
     * True when the WebSocket is connected AND the server handshake has completed
     * successfully. This is the canonical online check — use this instead of reading
     * [connectionState] directly when you only need a boolean online/offline signal.
     *
     * Note: "online" here means the app can communicate with the Homebase server.
     * It does NOT track per-contact social-graph connection state.
     */
    val isOnline: StateFlow<Boolean> = connectionState
        .map { it.isConnected }
        .stateIn(scope, SharingStarted.Eagerly, false)

    // The token each app drive's sync was retried on after an unconfirmed 401, until a round completes.
    private val retried401 = MutableStateFlow<Map<Uuid, String?>>(emptyMap())

    init {
        Logger.i(tag = "AuthLifecycle") { "AuthCC: collector started" }
        scope.launch {
            youAuthFlowManager.authState.collect {
                try {
                    onAuthStateChanged(it)
                } catch (e: Throwable) {
                    _loginMount.compareAndSet(LoginMount.Mounting, LoginMount.Failed)
                    throw e
                }
            }
        }
        for (app in appDrives.apps.keys) {
            // Against the sign-in as it is now, so one landing before the collector starts is still heard.
            val atStart = app.session.signIn.value
            scope.launch {
                app.session.signIn.dropWhile { it == atStart }.collect { token -> if (token != null) appSignedIn(app) }
            }
        }
        // A 401 on an app's own token while its drive syncs: signed out if refused, and its screen asks to sign in again.
        scope.launch {
            eventBus.events.collect { event ->
                val stopped = event as? BackendEvent.DriveEvent.Stopped ?: return@collect
                if (stopped.result == BackendEvent.DriveResult.Completed) retried401.update { it - stopped.driveId }
                val result = stopped.result as? BackendEvent.DriveResult.Aborted ?: return@collect
                if (result.reason != FailureKind.SessionExpired) return@collect
                if (driveSyncManager.driveStatuses.value[stopped.driveId]?.isRemote != false) return@collect
                val owner = appDrives.appOf(stopped.driveId)?.takeIf { it.session.signedIn } ?: return@collect
                // Off the collector: the check is a request, and later events mustn't wait on it.
                scope.launch {
                    try {
                        // The token still taken: a blip, retried once until a round completes.
                        val token = owner.session.signIn.value
                        val refused = owner.signOutIfRefused()
                        val retry = !refused && retried401.value[stopped.driveId] != token
                        if (retry && stopped.driveId in driveSyncManager.driveStatuses.value) {
                            retried401.update { it + (stopped.driveId to token) }
                            driveSyncManager.syncDrive(stopped.driveId)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Not a refusal: the drive's next round tries again.
                        Logger.w(e, tag = "AuthLifecycle") { "AuthCC: ${owner.session.app.slug}'s sign-in couldn't be checked after a 401" }
                    }
                }
            }
        }
        scope.launch {
            eventBus.events.collectLatest {
                if (it is BackendEvent.ConnectionOnline) {
                    // When offline always refetch profile if name is not set
                    if (ownerSessionRepository.user.value?.firstName == null) {
                        loadProfile()
                    }
                }
            }
        }
        scope.launch {
            eventBus.events.collect { event ->
                if (event is BackendEvent.Connecting) {
                    _connectionState.update { it.copy(isConnecting = true) }
                }
                // Back from the owner console (e.g. Vault made private): a drive key may arrive with the grants.
                if (event is BackendEvent.PermissionsExtensionReturned) {
                    scheduleGrantReconcile { readGrants(isRecentFine = false) }
                    // An app's own drive it was denied comes back on its grant, which the owner console may have just extended.
                    appDrives.apps.keys.filter { app -> app.session.signedIn && appDrives.apps[app].orEmpty().any { it.alias in driveSyncManager.deniedDrives.value } }
                        .forEach { app ->
                            scope.launch {
                                app.driveKeys.forget()
                                appSignedIn(app)
                            }
                        }
                }
            }
        }
    }

    suspend fun onAuthStateChanged(state: YouAuthState) {
        Logger.i(tag = "AuthLifecycle") { "AuthCC: onAuthStateChanged(${state::class.simpleName})" }
        logLifecycleSnapshot("onAuthStateChanged:${state::class.simpleName}")
        when (state) {
            is YouAuthState.Authenticated -> {
                _loginMount.value = LoginMount.Mounting
                // FIRST, before anything resolves a per-identity service: open this
                // identity's scope. runPostAuthenticatedOnce() below resolves out of it,
                // so opening later would build those objects in the wrong (or no) scope.
                // Re-opening for the same identity is a no-op, which matters because this
                // branch runs twice on a headless bootstrap that later promotes to
                // foreground. A different identity closes the previous scope here — the
                // backstop for a logout we never saw (token expiry, a swapped account).
                // From the state's own identity rather than a credentials lookup: it is the
                // identity this transition is about, it cannot be null, and it cannot race a
                // credential write. A null here would have left the UI gated below forever.
                identitySession.open(state.identity.domainName)
                // Signed in again (same identity, new token): the socket still runs on the old token.
                val signedInAgain = authToken != null && authToken != state.clientAuthToken
                authToken = state.clientAuthToken
                // Foreground-only UI preload — see kdoc on [headless]. Runs FIRST in
                // foreground mode (matches pre-headless-mode ordering: preload starts
                // local-DB warmups while drive mount + WS handshake happen in
                // parallel). Deferred to [promoteToForeground] in headless mode.
                val startedHeadless = headless
                if (!startedHeadless) {
                    runPostAuthenticatedOnce()
                    // Before the network work below: load() emits a local-only session first,
                    // and own-vs-peer rendering blocks on that emission.
                    loadProfile()
                }

                // Mount mandatory drives FIRST — before bootstrap, before any network I/O.
                // Encodes the invariant that this app's sync engine always syncs these
                // drives; nothing about the WS handshake or the registry should be able to
                // prevent them from appearing in driveStatuses.
                // Unconditional: BG sync's syncAll() needs the drives mounted.
                driveSyncManager.ensureMandatoryMounted()

                // Resolve the cross-device registry from the local index: everything below (WS connect,
                // profile load) would queue behind a server round-trip. Only without a local copy does it
                // ask the server, and then [scheduleRegistryReconcile] has nothing left to do. That runs on
                // a foreground start only (promoteToForeground replays it for a launch that began headless).
                // Unconditional: BG sync's syncAll() needs the drive list.
                val (initialDrives, hasServerAnswer) = driveRegistry.bootstrap(deferServerReconcile = true)
                // Resolve which optional drives this app token can actually READ before mounting
                // anything. The registry is the cross-device "activated" list and is NOT
                // permission-aware: a drive activated on another device (or before a permission
                // change) can appear here without this app holding a read grant. Mounting such a
                // drive makes the server 403 the REST query-batch AND close the whole notify
                // WebSocket — one unauthorized drive in EstablishConnectionRequest tears down the
                // socket, which surfaced as a dropped initial handshake + premature "connected".
                //
                // The grant fetch does NOT run here anymore (#1079): it's a network call that on a
                // bad network burned ~2.5 min and, upstream of connect()/loadProfile() in this same
                // coroutine, stalled the socket + avatar. Optional drives ~never lose a grant, so we
                // connect immediately with the local registry (retainGrantedDrives is a no-op while
                // grantedDriveIds is null) and reconcile in the background, with the grants the
                // socket's handshake answer brings — see [scheduleGrantReconcile]. The rare "in
                // registry but grant revoked" drive is pruned then (and is also self-healed reactively
                // by the DriveSync 403 unmount + the WS excludedDriveIds drop).

                // Pre-mount the granted optional drives so they're in driveSyncs when
                // onConnected fires start() + syncAll(). mountDrive() defers the network kick
                // while isRunning is false; syncAll() picks them up alongside the mandatory drives.
                // ownerOdinId is set for owner-hosted (peer/community) drives, null for own drives.
                for (drive in initialDrives.retainGrantedDrives()) {
                    driveSyncManager.mountDrive(drive.drive.alias, drive.label, drive.ownerOdinId)
                }
                _loginMount.value = LoginMount.Mounted
                logLifecycleSnapshot("drives mounted")

                // Stash the FULL registry list: it's the baseline for the registry-change observer
                // (an intentionally-skipped ungranted drive must not look like a brand-new mount)
                // and the replay source for promoteToForeground. connect() re-applies the grant
                // filter for the WebSocket subscription itself.
                lastAuthenticatedDrives = initialDrives

                if (headless) {
                    // A call answered from a headset/watch holds the WS in a push-woken process that never gets a UI.
                    if (wsHolds.held) connect(extraDrives = initialDrives)
                    // No registry fetch on a background wake: a drive activated on another device is found on the
                    // next foreground start (promoteToForeground reconciles).
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: Authenticated branch — mode=headless " +
                            "deferred=[onPostAuthenticated, connect, driveRegistry.start, loadProfile]"
                    }
                    return
                }

                // Race recovery: we started headless (so the foreground call above was skipped)
                // but promoteToForeground flipped us to foreground mid-bootstrap and bailed
                // because lastAuthenticatedDrives was still null — so its deferred
                // onPostAuthenticated never ran, leaving VaultStream/StickerStream/etc. unstarted
                // (the infinite spinner). We're past the headless return, so run it now;
                // runPostAuthenticatedOnce() is a no-op if the foreground path already ran it.
                runPostAuthenticatedOnce()
                // Guarded, unlike the call above: loadProfile has no once-gate, and a second
                // one would race a failed fetch's fallback over the resolved profile.
                if (startedHeadless) loadProfile()

                // #1108: don't open the notify WS if we authenticated while already backgrounded on a
                // push-capable platform — FCM + WorkManager HTTP cover background sync. setForeground(true)
                // reconnects on the next foreground. (Both this and applyWsHold branch on the same live
                // currentForeground, so they stay consistent without sharing a lock here.)
                val opensSocket = shouldKeepWebSocketConnected(currentForeground, backgroundSyncViaPush, wsHolds.held)
                if (opensSocket) {
                    connect(extraDrives = initialDrives)
                } else {
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: Authenticated — backgrounded on push-capable platform, deferring WS connect"
                    }
                }
                if (signedInAgain) refreshWsSubscription.trigger()
                // Owner-hosted (peer) drives don't ride the own-host WebSocket — open a per-owner
                // peer websocket for each so live community updates arrive over the owner's host.
                startPeerConnections(initialDrives)
                // Observe cross-device registry changes. We seed the diff baseline with the
                // bootstrap result so the chat-drive sync that later writes the same file
                // into the local index doesn't trigger a spurious onMount for drives that
                // are already mounted.
                driveRegistry.start(
                    onMount = { drive -> mountDrive(drive, persist = false) },
                    onUnmount = { driveId -> unmountDrive(driveId, persist = false) },
                    initialBaseline = initialDrives.mapTo(HashSet()) { it.drive.alias },
                )
                if (!hasServerAnswer) scheduleRegistryReconcile(initialDrives)
                // A socket's handshake answer brings the grants; with no socket they are read, off the critical path.
                if (!opensSocket) scheduleGrantReconcile { readGrants(isRecentFine = true) }
            }
            is YouAuthState.Initializing -> {
                // ignore
            }
            is YouAuthState.Unauthenticated -> {
                disconnect()
                authToken = null
                // Clear the drive snapshot that gates applyWsHold's authResolved check. Without
                // this a foreground transition after logout rebuilds a WS with no credentials,
                // whose connectOnce() returns false rather than throwing — so the reconnect loop
                // backs off and retries "No active credentials" forever (#1349).
                lastAuthenticatedDrives = null
                // Reset the post-auth gate so the next login re-runs onPostAuthenticated().
                postAuthGate.withLock { postAuthenticatedRan = false }
                // The profile is loaded here on auth (loadProfile); clear it on the
                // way out so the owner avatar/name doesn't bleed into the login screen
                // or the next identity. AuthCC owns the profile lifecycle, so it clears
                // it directly rather than over the bus.
                ownerSessionRepository.clear()
                // Broadcast session end so every stateful singleton clears its own
                // in-memory caches (conversations, messages, contacts, moments,
                // vault, …). Emitted AFTER disconnect() — WS is closed and DriveSync
                // stopped — so nothing can re-populate after the services reset.
                Logger.i(tag = "AuthLifecycle") { "AuthCC: emitting SessionEnded (logout)" }
                eventBus.tryEmit(BackendEvent.SessionEnded)
                // Then destroy the identity's scope: every scoped instance is dropped and
                // its onClose callback fired (coroutine scopes cancelled, collectors torn
                // down). After this, resolving identity-scoped state throws rather than
                // handing back a previous identity's object.
                //
                // Ordering note for the migration: tryEmit is not synchronous, so a
                // SessionEnded listener that resolves a scoped service could lose the race
                // with this close and throw. That race disappears as those listeners are
                // deleted — a scoped service has no reason to listen for the event that
                // destroys it — but until then, do not add new ones.
                identitySession.close()
            }
            else -> {
                disconnect()
            }
        }
    }

    /**
     * Flip out of headless mode and run any deferred foreground-only work
     * (`onPostAuthenticated`, `connect`, `driveRegistry.start`,
     * `loadProfile`) that the headless [onAuthStateChanged] branch skipped.
     *
     * Called by the first foreground entry point per process —
     * `MainActivity.onCreate` on Android, `MainViewController()` on iOS.
     * Both fire only on actual UI launch (FCM cold-wake doesn't trigger
     * either), which is exactly the signal we want.
     *
     * Idempotent: safe on Activity recreation (config change, return from
     * background) and on multiple iOS view-controller creates. Non-suspend
     * for caller ergonomics — the actual replay runs on the AuthCC scope.
     */
    fun promoteToForeground() {
        if (!headless) {
            Logger.d(tag = "AuthLifecycle") {
                "AuthCC: promoteToForeground() — already foreground, no-op"
            }
            return
        }
        headless = false
        val drives = lastAuthenticatedDrives
        if (drives == null) {
            Logger.i(tag = "AuthLifecycle") {
                "AuthCC: promoteToForeground() — flipped to foreground; auth not yet resolved, " +
                    "deferred work will run on the next Authenticated"
            }
            return
        }
        Logger.i(tag = "AuthLifecycle") {
            "AuthCC: promoteToForeground() — running deferred=[onPostAuthenticated, connect, " +
                "driveRegistry.start, loadProfile]"
        }
        scope.launch {
            runPostAuthenticatedOnce()
            connect(extraDrives = drives)
            startPeerConnections(drives)
            driveRegistry.start(
                onMount = { drive -> mountDrive(drive, persist = false) },
                onUnmount = { driveId -> unmountDrive(driveId, persist = false) },
                initialBaseline = drives.mapTo(HashSet()) { it.drive.alias },
            )
            scheduleRegistryReconcile(drives)
            loadProfile()
        }
    }

    /**
     * Single-line summary of session-critical state. Fired at every auth transition and
     * after each [_connectionState] mutation so a grep on `AuthLifecycle SNAPSHOT` gives
     * a complete narrative of the mount / connect / sync flow.
     */
    private fun logLifecycleSnapshot(label: String) {
        val statuses = driveSyncManager.driveStatuses.value
        val statusesSummary = if (statuses.isEmpty()) "{}" else statuses.entries.joinToString(
            prefix = "{", postfix = "}", separator = ", "
        ) { (id, s) -> "$id:${s.state::class.simpleName}" }
        val cs = _connectionState.value
        Logger.i(tag = "AuthLifecycle") {
            "AuthCC: SNAPSHOT[$label] " +
                "authState=${youAuthFlowManager.authState.value::class.simpleName} " +
                "isConnecting=${cs.isConnecting} isConnected=${cs.isConnected} " +
                "wsClient=${wsClient?.let { "WS[${it.instanceId}]" } ?: "null"} " +
                "dsmRunning=${driveSyncManager.isRunning} " +
                "driveStatuses=$statusesSummary"
        }
    }

    /**
     * Run [onPostAuthenticated] at most once per authenticated session. Called from the
     * foreground branch, [promoteToForeground]'s replay, and the race-recovery path in
     * [onAuthStateChanged]; the gate makes the narrow window where both the Authenticated
     * branch and a mid-bootstrap [promoteToForeground] reach it a single, safe run.
     */
    private suspend fun runPostAuthenticatedOnce() {
        val shouldRun = postAuthGate.withLock {
            if (postAuthenticatedRan) false else { postAuthenticatedRan = true; true }
        }
        if (shouldRun) onPostAuthenticated()
    }

    private fun loadProfile() {
        scope.launch {
            // Use getActiveCredentials() rather than requireActiveCredentials() —
            // a BackendEvent.ConnectionOnline racing with logout would otherwise
            // throw IllegalStateException on a scope with no exception handler,
            // crashing the process.
            val credentials = credentialsManager.getActiveCredentials() ?: run {
                Logger.d { "loadProfile: skipping — no active credentials" }
                return@launch
            }
            ownerSessionRepository.load(credentials.domain)
        }
    }

    /**
     * Initialises and starts the WebSocket client for this session.
     * Returns immediately — the connection is established asynchronously.
     * React to successful connection via the [onConnected] callback below,
     * which fires only after the server handshake (deviceHandshakeSuccess) completes.
     *
     * Guarded by [wsClient] null-check so it is safe to call repeatedly; only
     * the first call per session does anything.
     *
     * @param extraDrives optional drives to subscribe to in addition to
     *   [mandatorySyncDrives]. The fresh-login path passes the bootstrap result
     *   directly (because the local DB may not contain the registry file yet); all
     *   other call sites — mid-session reconnects in particular — fall through to
     *   `driveRegistry.loadDrives()`, which reads the (now-populated) local index.
     */
    private suspend fun connect(extraDrives: List<LabeledDrive>? = null) {
        Logger.i(tag = "AuthLifecycle") {
            "AuthCC: connect() called (wsClient=${wsClient?.let { "WS[${it.instanceId}]" } ?: "null"}, " +
                "extraDrives=${extraDrives?.size})"
        }
        if (wsClient != null) {
            // This guard is what would surface the "stale wsClient from previous session"
            // hypothesis. If a logout's disconnect() left wsClient non-null, every
            // subsequent login no-ops here and the WS handshake never happens — which is
            // exactly the second-login symptom we're tracking down.
            Logger.w(tag = "AuthLifecycle") {
                "AuthCC: connect() SHORT-CIRCUITED — wsClient[${wsClient!!.instanceId}] already exists"
            }
            return
        }

        // Filter to drives this app token can read — covers reconnects (extraDrives == null →
        // loadDrives()) and the login/promote paths, so an ungranted drive is never put on the
        // WebSocket subscription where it would make the server close the socket.
        val optionalDrives = (extraDrives ?: driveRegistry.loadDrives()).retainGrantedDrives()
        _connectionState.update { it.copy(isConnecting = true) }
        val session = grantSession
        val apps = SocketAppSet(
            // Own-host WebSocket subscribes to own drives only. Peer (owner-hosted) drives get
            // their own per-owner connection via [startPeerConnections] / [PeerWebSocketManager].
            opener = ChatSocketApp(
                AppConfig.APP,
                (mandatorySyncDrives + optionalDrives).filter { it.ownerOdinId == null && !it.drive.alias.ownedByApp() }.map { it.drive },
                eventBus,
                resync = driveSyncManager::resyncDriveAtConnect,
                onGrants = { reconcileHandshakeGrants(it, session) },
            ),
            // Turned on: mounted on this device.
            added = appDrives.apps.map { (app, drives) ->
                SocketApp(app, drives.filter { it.alias in driveSyncManager.driveStatuses.value })
            },
            credentialsManager = credentialsManager,
            driveSyncManager = driveSyncManager,
            eventBus = eventBus,
            databaseManager = databaseManager,
            scope = scope,
            isInForeground = { currentForeground },
        )
        val client =
            OdinWebSocketClient(
                credentialsManager = credentialsManager,
                scope = scope,
                eventBus = eventBus,
                apps = apps,
                // Fires asynchronously once the server handshake has completed.
                // We mark the connection state and then run post-connect setup in a
                // background coroutine:
                //   1. driveSyncManager.start/syncAll() — catch up on inbound drive changes.
                //   2. outboxSync.clearCheckout()       — clear any stale checked-out items
                //                                         from before the disconnect.
                //   3. outboxSync.setOnline(true)       — only enable outbox sending AFTER
                //                                         sync and cleanup are done, ensuring
                //                                         a clean send window.
                //   4. outboxSync.send()                — flush the outbox queue.
                onConnected = {
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: onConnected fired for ${wsClient?.let { "WS[${it.instanceId}]" } ?: "null-wsClient"}"
                    }
                    _connectionState.update { it.copy(isConnected = true) }
                    // Also clears the latch: a later session on this same process whose token
                    // dies must be able to trigger the logout again.
                    consecutiveUpgradeAuthFailures = 0
                    deadTokenLogoutStarted = false
                    logLifecycleSnapshot("onConnected")
                    scope.launch {
                        try {
                            // start() must be called on every (re)connect — not just the first —
                            // because pause() sets isRunning=false on disconnect, and syncAll()
                            // would silently skip if isRunning is still false.
                            driveSyncManager.start()

                            driveSyncManager.syncAll(appsListening = apps::awaitApps)
                            Logger.i(tag = "AuthLifecycle") { "AuthCC: onConnected post-sync done" }
                        } catch (e: Exception) {
                            Logger.e(throwable = e, tag = "AuthLifecycle") { "AuthCC: syncAll() failed on connect" }
                        } finally {
                            if (_connectionState.value.isConnected) {
                                _connectionState.update { it.copy(isConnecting = false) }
                            }
                            // Instrumentation: confirm the post-connect cleanup
                            // actually runs (this is the only place zombie
                            // checked-out outbox rows get revived). A missing
                            // "onConnected → clearCheckout" line in the log means
                            // onConnected never fired (no clean WS handshake).
                            Logger.i(tag = "AuthLifecycle") { "AuthCC: onConnected → clearCheckout() + setOnline(true) + send()" }
                            outboxSync.clearCheckout()
                            outboxSync.setOnline(true)
                            outboxSync.send()
                        }
                    }
                },
                onDisconnected = {
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: onDisconnected fired for ${wsClient?.let { "WS[${it.instanceId}]" } ?: "null-wsClient"}"
                    }
                    outboxSync.setOnline(false)
                    _connectionState.update { it.copy(isConnected = false, isConnecting = false) }
                    driveSyncManager.pause()
                    logLifecycleSnapshot("onDisconnected")
                },
                onConnectError = { e ->
                    Logger.w(throwable = e, tag = "AuthLifecycle") {
                        "AuthCC: onConnectError for ${wsClient?.let { "WS[${it.instanceId}]" } ?: "null-wsClient"}: ${e.message}"
                    }
                    outboxSync.setOnline(false)
                    _connectionState.update { it.copy(isConnected = false, isConnecting = false) }
                    logLifecycleSnapshot("onConnectError")
                    consecutiveUpgradeAuthFailures =
                        nextUpgradeAuthFailureCount(consecutiveUpgradeAuthFailures, e)
                    if (consecutiveUpgradeAuthFailures >= DEAD_TOKEN_THRESHOLD) {
                        startDeadTokenLogout()
                    }
                }
            )
        // Published before the foreground state is read, and read again until what was written holds: a setForeground()
        // in between either finds this client or is read here, so a socket built in the background takes the right pace.
        wsClient = client
        do {
            val foreground = currentForeground
            client.isInForeground = foreground
        } while (foreground != currentForeground)
        Logger.i(tag = "AuthLifecycle") { "AuthCC: WS[${client.instanceId}] created, start() invoked" }
        client.start()
    }

    fun setForeground(foreground: Boolean) {
        // #1109: one consolidated, greppable transition line carrying the duration of the window that
        // just ended plus the active location profile — so a day's log gives a clean fg/bg breakdown
        // (and background-window attribution) from a single `grep BgTrace` instead of hand-stitching.
        if (foreground != currentForeground) {
            val now = UnixTimeUtc().milliseconds
            BgTrace.log(BgTrace.transition(foreground, now - lastTransitionAtMs, locationProfileLabel()))
            currentForeground = foreground
            lastTransitionAtMs = now
        }
        // Keep backoff/ping cadence in sync for the cases where the WS stays open (Desktop/Web, or a
        // foreground transition before applyWsHold reconnects).
        wsClient?.isInForeground = foreground
        // #1108: close the WS when backgrounded on a push-capable platform; reconnect on foreground.
        scope.launch {
            applyWsHold()
            // After the hold settles: a reconnect's syncAll covers the drives; a WebSocket kept open (desktop, web) doesn't.
            if (foreground && isOnline.value) driveSyncManager.syncAllFailed()
        }
    }

    /** Keeps the notify WS up while backgrounded on a push-capable platform; held until every reason is released. */
    fun holdWebSocket(reason: String) {
        if (wsHolds.hold(reason)) scope.launch { applyWsHold() }
    }

    fun releaseWebSocket(reason: String) {
        if (wsHolds.release(reason)) scope.launch { applyWsHold() }
    }

    /**
     * Idempotent WS "hold" mirroring [LocationTrackingCoordinator]'s GPS hold (#1108): keep the notify
     * WS connected only when [shouldKeepWebSocketConnected] is true, otherwise close it for the
     * background window and rely on FCM push + WorkManager HTTP sync. Reads [currentForeground] LIVE
     * inside the lock, so two out-of-order launches (a rapid bg→fg) still converge on the latest
     * state — the last to run re-reads the shared field.
     */
    private suspend fun applyWsHold() {
        wsLifecycleMutex.withLock {
            val authResolved = wsAuthResolved(lastAuthenticatedDrives != null, headless, wsHolds.held)
            when (wsHoldDecision(currentForeground, backgroundSyncViaPush, wsClient != null, authResolved, wsHolds.held)) {
                // Rebuild a WS we tore down for background. connect()'s own wsClient != null guard
                // makes a redundant call a no-op.
                WsHoldAction.CONNECT -> {
                    Logger.i(tag = "AuthLifecycle") { "AuthCC: foregrounded — reconnecting WS" }
                    connect()
                }
                WsHoldAction.PARK -> {
                    val old = wsClient!! // PARK is only returned when a client is present
                    wsClient = null
                    old.close()
                    // close() never fires onDisconnected, so the connection is marked offline here: a stale
                    // isOnline would make BackgroundSyncOrchestrator skip the FCM→HTTP background sync.
                    // The outbox stays online: closing the WS by choice says nothing about the network,
                    // and a send finishing in the background must upload then, not on the next foreground.
                    _connectionState.update { connectionStateAfterWsPark(it) }
                    BgTrace.log(BgTrace.wsPark("backgrounded-push-covered"))
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: WS[${old.instanceId}] closed for background (push-covered)"
                    }
                }
                WsHoldAction.NONE -> {}
            }
        }
    }

    /**
     * Activate an optional add-on drive. When [persist] is true (default), appends the
     * drive to the registry list file on the Chat drive so the activation syncs to the
     * user's other devices. Hot-mounts the drive in [DriveSyncManager] (HTTP polling
     * starts immediately) and schedules a debounced WebSocket reconnect so real-time
     * push arrives within [REFRESH_DEBOUNCE_MS]. Multiple rapid calls coalesce.
     *
     * Pass `persist = false` when the activation originated elsewhere (e.g. another
     * device already wrote the registry update, and the Chat-drive observer surfaced
     * it locally) — persisting again would just churn the file with the same content.
     */
    suspend fun mountDrive(drive: LabeledDrive, persist: Boolean = true) {
        // Must not throw: callers activate add-ons from a viewModelScope with no handler.
        if (persist) driveRegistry.addDriveBestEffort(drive)
        // Its own app was refused it: only that app's sign-in or extended grant brings it back, not an activation.
        if (drive.ownerOdinId == null && drive.drive.alias.ownedByApp() && drive.drive.alias in driveSyncManager.deniedDrives.value) return
        val owner = drive.ownerOdinId
        val newlyMounted = driveSyncManager.mountDrive(drive.drive.alias, drive.label, owner)
        if (!newlyMounted) {
            // Redundant mount — drive was already in DSM. Skipping the refresh
            // trigger is critical: refreshWsSubscription.trigger() would close
            // an in-flight WebSocket connection 500ms later, which is exactly
            // the regression that broke the post-login sync when VaultViewModel
            // reactively re-mounted a drive that AuthCC had already mounted at
            // login time. Logged loud so we can spot redundant callers.
            Logger.w(tag = "AuthLifecycle") {
                "AuthCC: mountDrive(${drive.drive.alias}, ${drive.label}) — already mounted, " +
                    "skipping WS-refresh trigger"
            }
            return
        }
        if (owner != null) {
            // Peer drive: open/extend the per-owner peer websocket instead of reconnecting the
            // own-host socket (the community drive isn't hosted on creds.domain).
            peerOwnersMutex.withLock { peerDriveOwners[drive.drive.alias] = owner to drive.drive }
            peerWebSocketManager.mount(owner, drive.drive)
        } else {
            // An explicit activation means the read grant was JUST obtained — typically seconds
            // ago, in a browser. [grantedDriveIds] is a snapshot taken at connect time, so it
            // predates that grant, and [retainGrantedDrives] would filter this very drive out of
            // the subscription we are rebuilding for it. The drive would stay mounted (HTTP sync
            // works, the grant is live server-side) but deaf to push: files written afterwards
            // only surface on the next app start.
            //
            // So resolve the grant set first, then rebuild. Runs in [scope], not the caller's:
            // an add-on activates from a viewModelScope that may die with the screen. A failed
            // fetch leaves the set null, which disables the filter entirely — the drive is
            // included rather than dropped, so the socket is rebuilt either way.
            val session = grantSession
            scope.launch {
                // Rare and consequential (it closes and reopens the socket), so it says so.
                Logger.i(tag = "AuthLifecycle") {
                    "AuthCC: activation of '${drive.label}' (${drive.drive.alias}) — refreshing " +
                        "drive grants, then rebuilding the WS subscription"
                }
                try {
                    takeGrantedDriveIds(readGrants(isRecentFine = false), session)
                } finally {
                    refreshWsSubscription.trigger()
                }
            }
        }
    }

    /**
     * Mount a community drive hosted on another identity ([ownerOdinId]) directly. Part 1 transport
     * affordance for exercising the validation gate against a real existing community before the
     * Part 2 feature (and its registry entries) exists. Defaults to `persist = false` so it doesn't
     * write the cross-device registry.
     */
    suspend fun mountPeerDrive(
        ownerOdinId: OdinId,
        communityDrive: TargetDrive,
        label: String,
        persist: Boolean = false,
    ) {
        mountDrive(LabeledDrive(communityDrive, label, ownerOdinId), persist = persist)
    }

    /** Open a peer websocket for every owner-hosted drive in [drives]. No-op for own drives. */
    private suspend fun startPeerConnections(drives: List<LabeledDrive>) {
        for (drive in drives) {
            val owner = drive.ownerOdinId ?: continue
            peerOwnersMutex.withLock { peerDriveOwners[drive.drive.alias] = owner to drive.drive }
            peerWebSocketManager.mount(owner, drive.drive)
        }
    }

    /**
     * Deactivate an optional add-on drive. When [persist] is true (default), removes the
     * drive from the registry list file on the Chat drive so the change syncs to the
     * user's other devices. Unmounts from [DriveSyncManager] and schedules a debounced
     * WebSocket reconnect.
     *
     * Intended for user-initiated removals and for the Chat-drive observer's unmount
     * callback (which passes `persist = false` because the change originated elsewhere).
     * The 403/PermissionDenied auto-unmount goes straight to [DriveSyncManager.denyDrive],
     * bypassing this path on purpose — re-subscribing would just get rejected again, and we do NOT
     * want to propagate a permission-denied condition as a registry list mutation to other devices.
     * [denied] is for the grant check's prune: recorded like a 403, so a grant given back mounts it again.
     */
    suspend fun unmountDrive(driveId: Uuid, persist: Boolean = true, denied: Boolean = false) {
        if (persist) driveRegistry.removeDrive(driveId)
        if (denied) driveSyncManager.denyDrive(driveId) else driveSyncManager.unmountDrive(driveId)
        val peer = peerOwnersMutex.withLock { peerDriveOwners.remove(driveId) }
        if (peer != null) {
            // Peer drive: tear down its per-owner websocket rather than reconnecting the own-host one.
            peerWebSocketManager.unmount(peer.first, peer.second)
        } else {
            refreshWsSubscription.trigger()
        }
    }

    // Close the current WebSocket and open a new one. [connect] reads the DriveRegistry
    // fresh each call, so the new socket's drive subscription reflects the latest mount/
    // unmount state. Called via [refreshWsSubscription] after the debounce window elapses.
    // No-op when [wsClient] is null: logged-out or pre-auth bursts don't need a reconnect —
    // the next organic [connect] call (on login or reconnect) will read the fresh registry.
    private suspend fun reconnectWebSocket() {
        // Serialized with [applyWsHold] so a background close and a drive-subscription reconnect
        // can't interleave. connect() is invoked while holding the lock and must not take it.
        wsLifecycleMutex.withLock {
            val old = wsClient ?: return@withLock
            wsClient = null
            old.close()
            connect()
        }
    }

    private suspend fun disconnect() {
        Logger.i(tag = "AuthLifecycle") {
            "AuthCC: disconnect() begin (wsClient=${wsClient?.let { "WS[${it.instanceId}]" } ?: "null"})"
        }
        // Before driveRegistry.stop() clears the baseline this job diffs against.
        registryReconcileJob?.cancel()
        registryReconcileJob = null
        // Before refreshWsSubscription.cancel(): its prune path calls trigger(), which would re-arm
        // the debouncer — and unmount drives — against a session already being torn down (#1237).
        // Forget which drives this identity could read. The field is a snapshot of ONE app
        // token's grants, and it outlived the session it belonged to: on the next login
        // retainGrantedDrives() applied the previous token's answer and silently dropped a drive
        // that had been granted in between — the mount decision ran ~700ms before the fresh
        // grants resolved, and nothing re-mounts afterwards.
        //
        // Null is the documented "grants unknown" state that makes retainGrantedDrives a no-op,
        // which is exactly what a fresh connect wants: mount from the local registry and let
        // scheduleGrantReconcile prune in the background.
        synchronized(grantState) {
            grantSession++
            grantReconcileJob.getAndSet(null)?.cancel()
            grantedDriveIds = null
            reconciledHandshake = null
        }
        _loginMount.value = LoginMount.Idle
        refreshWsSubscription.cancel()
        driveRegistry.stop()
        // Close every per-owner peer websocket so a second login doesn't inherit the first user's
        // community connections.
        peerWebSocketManager.reset()
        peerOwnersMutex.withLock { peerDriveOwners.clear() }
        outboxSync.setOnline(false)
        // Keep isConnecting = true so the next login cycle correctly starts in
        // StartupState.Loading.  While logged out the auth state is Unauthenticated,
        // so isConnecting has no visible effect on the UI.
        _connectionState.update { it.copy(isConnected = false, isConnecting = true) }
        wsClient?.close()
        wsClient = null
        driveSyncManager.stop()
        Logger.i(tag = "AuthLifecycle") { "AuthCC: disconnect() end (wsClient nulled)" }
        logLifecycleSnapshot("disconnect end")
    }

    private suspend fun readGrants(isRecentFine: Boolean) = ZkKeyStore.reread(isRecentFine)?.permissionContext

    /** Whether [write] ran: only for a caller still active, in the session it was started for. */
    private suspend inline fun writeGrantState(session: Int, write: () -> Unit): Boolean {
        val active = currentCoroutineContext().isActive
        return synchronized(grantState) { (active && session == grantSession).also { if (it) write() } }
    }

    // Null, as from a read that failed: the filter is off and nothing is pruned. Null too when it wasn't written.
    private suspend fun takeGrantedDriveIds(granted: PermissionContext?, session: Int): Set<String>? {
        if (granted == null) {
            Logger.w(tag = "AuthLifecycle") {
                "AuthCC: security context unavailable — drive-grant filter disabled this cycle"
            }
            writeGrantState(session) { grantedDriveIds = null }
            return null
        }
        val readable = granted.driveGrants
            .filter { (it.permissionedDrive.permission.sumOf { p -> p.value } and DrivePermission.Read.value) != 0 }
            .mapTo(mutableSetOf()) { normalizeDriveId(it.permissionedDrive.drive.alias) }
        if (!writeGrantState(session) { grantedDriveIds = readable }) return null
        Logger.i(tag = "AuthLifecycle") { "AuthCC: readable drive grants resolved (count=${readable.size})" }
        return readable
    }

    /**
     * The reconcile for a socket's handshake answer, once per version of its grants: the reconcile can rebuild the
     * socket, and the next handshake's same grants must not start it again. An answer without usable grants leaves
     * them to be read, in the background, once as well.
     */
    private fun reconcileHandshakeGrants(granted: HandshakeGrants?, session: Int) {
        val handshake = ReconciledHandshake(granted?.version)
        if (handshake == reconciledHandshake) return
        scheduleGrantReconcile(session, handshake) {
            if (granted == null) readGrants(isRecentFine = true) else granted.permissions.also(trimGrants)
        }
    }

    /**
     * Resolve read grants in the background, prune any *live* optional drive we've lost the grant for,
     * and mount again a drive a 403 took down this session once its grant is back. Never gates startup.
     * Cancel-and-relaunch: the latest grants win. Both use `persist = false`: the persisted DriveRegistry
     * stays as it is.
     */
    private fun scheduleGrantReconcile(session: Int = grantSession, handshake: ReconciledHandshake? = null, grants: suspend () -> PermissionContext?) {
        // Lazy: the one before is cancelled and this one cancellable before it runs, whoever else schedules one now.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val granted = takeGrantedDriveIds(grants(), session) ?: return@launch // grants unknown → prune nothing
            val mandatory = mandatorySyncDrives.mapTo(HashSet()) { it.drive.alias }
            val active = driveSyncManager.driveStatuses.value.keys
            val toPrune = drivesToPrune(active, mandatory, granted).filterNot { it.ownedByApp() }
            for (driveId in toPrune) {
                Logger.w(tag = "AuthLifecycle") {
                    "AuthCC: read grant revoked — pruning drive $driveId from the live session"
                }
                unmountDrive(driveId, persist = false, denied = true)
            }
            // A drive a 403 took down comes back once its grant does, as from the extend-permissions dialog.
            for ((driveId, label) in deniedNowGranted(driveSyncManager.deniedDrives.value, granted).filterKeys { !it.ownedByApp() }) {
                Logger.i(tag = "AuthLifecycle") { "AuthCC: read grant back — mounting $label ($driveId) again" }
                // Not mountDrive(): the grants were just read, and its own read would outlive this job.
                if (driveSyncManager.mountDrive(driveId, label, onlyIfDenied = true)) refreshWsSubscription.trigger()
            }
            // The socket leaves out a drive its handshake refused until a new socket starts, mounted or not.
            if (wsClient?.apps?.opener?.excludedDriveIds?.any { normalizeDriveId(it.toString()) in granted } == true) {
                refreshWsSubscription.trigger()
            }
            if (handshake != null) writeGrantState(session) { reconciledHandshake = handshake }
        }
        val isThisSessions = synchronized(grantState) { (session == grantSession).also { if (it) grantReconcileJob.getAndSet(job)?.cancel() } }
        if (isThisSessions) job.start() else job.cancel()
    }

    /**
     * The server half of the deferred [DriveRegistry.bootstrap]: hot-mount anything the
     * server registry lists that [known] doesn't — a drive activated on the user's other
     * device. Uses the same `persist = false` path as the cross-device registry observer,
     * so a discovery here is indistinguishable downstream from one the chat-drive sync made.
     *
     * Foreground starts only: a background wake leaves it to the next one.
     *
     * Cancelled in [disconnect] so a reconcile still in flight at logout can't mount drives
     * into a dead session.
     */
    private fun scheduleRegistryReconcile(known: List<LabeledDrive>) {
        val knownIds = known.mapTo(HashSet()) { it.drive.alias }
        registryReconcileJob?.cancel()
        registryReconcileJob = scope.launch {
            driveRegistry.reconcileWithServer(knownIds) { drive ->
                lastAuthenticatedDrives = (lastAuthenticatedDrives ?: emptyList()) + drive
                mountDrive(drive, persist = false)
            }
        }
    }

    /**
     * Wait for an in-flight [scheduleRegistryReconcile] to finish, so a sync sees a drive activated on another
     * device. Only a foreground start reconciles: on a background wake there is nothing to wait for.
     */
    suspend fun awaitRegistryReconcile() {
        registryReconcileJob?.join()
    }

    private fun Uuid.ownedByApp() = appDrives.appOf(this) != null


    /** An app's own drive denied on an older grant, mounted again as a sign-in brings it back: for a grant that reads it now. */
    suspend fun mountDenied(drive: LabeledDrive) {
        val denied = driveSyncManager.deniedDrives.value[drive.drive.alias] ?: return
        if (driveSyncManager.mountDrive(drive.drive.alias, denied, onlyIfDenied = true)) refreshWsSubscription.trigger()
    }

    // A new sign-in brings its drives back: one denied on the old token is mounted again, the rest synced.
    private suspend fun appSignedIn(app: AppClient) {
        if (credentialsManager.getActiveCredentials() == null) return
        var remounted = false
        // Rows held for want of this sign-in, as a first setup's, wait no longer than it, whatever the resync does.
        try {
            outboxSync.runAppSignInHolds(app.session.app.slug)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, tag = "AuthLifecycle") { "AuthCC: ${app.session.app.slug}'s held uploads weren't released" }
        }
        for (drive in appDrives.apps[app].orEmpty()) {
            try {
                outboxSync.runSignInHolds(drive.alias)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, tag = "AuthLifecycle") { "AuthCC: ${app.session.app.slug}'s held uploads on ${drive.alias} weren't released" }
            }
            try {
                val denied = driveSyncManager.deniedDrives.value[drive.alias]
                if (denied != null) remounted = driveSyncManager.mountDrive(drive.alias, denied, onlyIfDenied = true) || remounted
                // Not running yet: the start's syncAll takes it.
                else if (driveSyncManager.isRunning && drive.alias in driveSyncManager.driveStatuses.value) driveSyncManager.syncDrive(drive.alias)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unmounted meanwhile, as when the app was turned off: the next drive still comes back.
                Logger.w(e, tag = "AuthLifecycle") { "AuthCC: ${app.session.app.slug}'s drive ${drive.alias} wasn't brought back" }
            }
        }
        // The socket took the app's drives as they were mounted when it opened.
        if (remounted) refreshWsSubscription.trigger()
    }


    /**
     * Drop drives this app token has no read grant for (see [grantedDriveIds]); an app's own drive is its grant. No-op
     * when the grant set is unknown. Applied to optional/registry drives only — mandatory drives are always required and
     * are never filtered here.
     */
    private fun List<LabeledDrive>.retainGrantedDrives(): List<LabeledDrive> {
        val granted = grantedDriveIds ?: return this
        return filter { ld ->
            val ok = (ld.ownerOdinId == null && ld.drive.alias.ownedByApp()) || normalizeDriveId(ld.drive.alias.toString()) in granted
            if (!ok) {
                Logger.w(tag = "AuthLifecycle") {
                    "AuthCC: skipping drive '${ld.label}' (${ld.drive.alias}) — app token has no read " +
                        "grant; not mounting/subscribing it (avoids server WS close + REST 403)"
                }
            }
            ok
        }
    }


    /**
     * #1349: the client token is dead — the registration was revoked server-side. Tear the session
     * down through the normal logout path, so `authState` flips to Unauthenticated and AppNavHost
     * routes to Login. `force = true` skips the server-side logout notify, which would only 401 too.
     *
     * Deliberately NOT a 403 path: a 403 means one drive's ACL was revoked and is already handled
     * per-drive by DriveSync (unmount for the session). Only a 401 means the whole token is void.
     */
    private fun startDeadTokenLogout() {
        if (deadTokenLogoutStarted) return
        deadTokenLogoutStarted = true
        Logger.w(tag = "AuthLifecycle") { "AuthCC: client token is dead — logging out" }
        // Main, not this scope's default dispatcher. This used to be load-bearing: logout()
        // flips authState, AuthConnectionCoordinator then closes the Koin identity scope, and
        // a recomposition landing in between resolved from a closed scope and died on main
        // (#1349). IdentityScope now recovers from that read (#1373), so the hop is ordering
        // hygiene — it matches every other caller, which log out from viewModelScope — rather
        // than a correctness gate.
        scope.launch(Dispatchers.Main.immediate) {
            try {
                youAuthFlowManager.logout(force = true)
            } catch (e: Exception) {
                deadTokenLogoutStarted = false
                Logger.e(throwable = e, tag = "AuthLifecycle") { "AuthCC: dead-token logout failed" }
            }
        }
    }

    companion object {
        private const val REFRESH_DEBOUNCE_MS = 500L
    }
}

/**
 * #1349: how many consecutive WS-upgrade 401s mean the client token is dead rather than a one-off
 * server hiccup. Each one is a separate server response that specifically rejected this token.
 */
internal const val DEAD_TOKEN_THRESHOLD = 3

/**
 * The consecutive WS-upgrade-401 count after a connect attempt failed with [error]. Only an upgrade
 * 401 advances the count; every other failure resets it, and a successful connect resets it at the
 * call site — so a single transient 401 can never reach [DEAD_TOKEN_THRESHOLD]. Pure so the
 * spurious-logout guard is unit-tested directly.
 */
internal fun nextUpgradeAuthFailureCount(previous: Int, error: Throwable): Int =
    if (error.isWebSocketUpgradeUnauthorized()) previous + 1 else 0

// [grantsVersion] null: a handshake answer without usable grants.
private data class ReconciledHandshake(val grantsVersion: String?)

// Match compareStringUuId's normalization so drive ids compare regardless of hyphen/case format.
internal fun normalizeDriveId(driveId: String): String = driveId.lowercase().replace("-", "")

/**
 * The live optional drives to prune because their read grant was revoked (#1079): [active] drives
 * (from DriveSyncManager.driveStatuses) that are not mandatory and not in the [granted] set.
 * Mandatory drives (chat/contacts/profile) are never pruned.
 */
internal fun drivesToPrune(active: Set<Uuid>, mandatory: Set<Uuid>, granted: Set<String>): List<Uuid> =
    active.filter { it !in mandatory && normalizeDriveId(it.toString()) !in granted }

/** The drives a 403 took down ([denied], by id with their labels) whose read grant is back. */
internal fun deniedNowGranted(denied: Map<Uuid, String>, granted: Set<String>): Map<Uuid, String> =
    denied.filterKeys { normalizeDriveId(it.toString()) in granted }

/**
 * Whether the notify WebSocket should be kept connected (#1108). Keep it while [foreground]; and on
 * platforms WITHOUT a push fallback ([backgroundSyncViaPush] == false, i.e. Desktop/Web) keep it
 * regardless. Suppress it only when backgrounded on a push-capable platform (Android/iOS), where FCM
 * push + WorkManager HTTP sync cover background work. Pure so the policy is unit-tested directly.
 */
internal fun shouldKeepWebSocketConnected(foreground: Boolean, backgroundSyncViaPush: Boolean, held: Boolean = false): Boolean =
    foreground || !backgroundSyncViaPush || held

/** A held WS (an active call) is a legitimate reason to connect while headless: no UI will ever promote the process. */
internal fun wsAuthResolved(drivesResolved: Boolean, headless: Boolean, held: Boolean): Boolean =
    drivesResolved && (!headless || held)

internal enum class WsHoldAction { CONNECT, PARK, NONE }

/**
 * The action [AuthConnectionCoordinator.applyWsHold] should take (#1108), given the desired state.
 * [wsPresent] = a live wsClient currently exists; [authResolved] = auth has resolved this session and
 * we're out of headless mode (so a rebuild is legitimate). CONNECT rebuilds a WS we tore down for
 * background; PARK closes the live WS for the background window; NONE leaves things as they are. Pure
 * so the control flow — including "don't connect before auth resolves" and "don't park a WS that's
 * already gone" — is unit-tested directly.
 */
internal fun wsHoldDecision(
    foreground: Boolean,
    backgroundSyncViaPush: Boolean,
    wsPresent: Boolean,
    authResolved: Boolean,
    held: Boolean = false,
): WsHoldAction = when {
    shouldKeepWebSocketConnected(foreground, backgroundSyncViaPush, held) ->
        if (!wsPresent && authResolved) WsHoldAction.CONNECT else WsHoldAction.NONE
    wsPresent -> WsHoldAction.PARK
    else -> WsHoldAction.NONE
}

/**
 * The connection state after the WS is parked for background (#1108): offline and not connecting.
 * Extracted so a test locks the invariant that a park marks us offline — required because
 * OdinWebSocketClient.close() never fires onDisconnected, so without this the state would stay
 * stale-connected and BackgroundSyncOrchestrator would skip the FCM→HTTP background sync.
 */
internal fun connectionStateAfterWsPark(current: AuthConnectionState): AuthConnectionState =
    current.copy(isConnected = false, isConnecting = false)

@Immutable
data class AuthConnectionState(
    val isConnecting: Boolean = true,
    /** True only after the WebSocket TCP connection is established AND the server
     *  handshake (deviceHandshakeSuccess) has been received. False at all other times.
     *  Use [AuthConnectionCoordinator.isOnline] for a named reactive check. */
    val isConnected: Boolean = false,
)

/** Maps this state to the 3-state UI enum used by avatar indicators and UI state. */
fun AuthConnectionState.toConnectionStatus(): AppConnectionStatus = when {
    isConnected  -> AppConnectionStatus.Connected
    isConnecting -> AppConnectionStatus.Connecting
    else         -> AppConnectionStatus.Disconnected
}

/** The named reasons features have given for keeping the notify WS up in the background; the coordinator never learns what they are. */
class WebSocketHolds {
    private val current = MutableStateFlow<Set<String>>(emptySet())

    val held: Boolean get() = current.value.isNotEmpty()

    /** True when [reason] was not already holding. */
    fun hold(reason: String): Boolean = change { it + reason }

    /** True when [reason] was holding. */
    fun release(reason: String): Boolean = change { it - reason }

    private inline fun change(next: (Set<String>) -> Set<String>): Boolean {
        while (true) {
            val before = current.value
            val after = next(before)
            if (after == before) return false
            if (current.compareAndSet(before, after)) return true
        }
    }
}
