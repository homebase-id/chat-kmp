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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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

    // Only [openOrCloseSocket] takes it: building a client reads the drive list first, and a second build
    // or a close during that read would leave a client nobody closes.
    private val wsLifecycleMutex = kotlinx.coroutines.sync.Mutex()

    private var authToken: String? = null

    // Coalesces bursts of mountDrive/unmountDrive calls into a single WebSocket reconnect.
    // [OdinWebSocketClient] freezes its drive-subscription list at construction time, so we
    // have to close and reopen the socket to pick up a registry change mid-session. If a user
    // activates two add-ons back-to-back, we want one reconnect, not two.
    private val refreshWsSubscription = DebouncedAction(scope, REFRESH_DEBOUNCE_MS) {
        openOrCloseSocket(replace = true)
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
    // UI preload, or start the registry observer.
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

    // Background grant-refresh + prune (#1079); cancel-and-relaunched on foreground promotion.
    private var grantReconcileJob: Job? = null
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
            eventBus.events.collect { event ->
                if (event is BackendEvent.Connecting) {
                    _connectionState.update { it.copy(isConnecting = true) }
                }
                // Back from the owner console (e.g. Vault made private): a drive key may arrive with the grants.
                if (event is BackendEvent.PermissionsExtensionReturned) {
                    scheduleGrantReconcile(isRecentFine = false)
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
                if (!headless) runPostAuthenticatedOnce()
                // In a background start too: it reads the disk only. Before the network work below:
                // load() emits a local-only session first, and own-vs-peer rendering blocks on that emission.
                loadProfile()

                // Mount mandatory drives FIRST — before bootstrap, before any network I/O.
                // Encodes the invariant that this app's sync engine always syncs these
                // drives; nothing about the WS handshake or the registry should be able to
                // prevent them from appearing in driveStatuses.
                // Unconditional: BG sync's syncAll() needs the drives mounted.
                driveSyncManager.ensureMandatoryMounted()

                // From the local index: everything below (WS connect, profile load) would queue behind a server
                // round-trip. When this didn't ask, [scheduleRegistryReconcile] does after connect, on a foreground
                // start only. Unconditional: BG sync's syncAll() needs the drive list.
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
                // grantedDriveIds is null) and reconcile in the background — see
                // [scheduleGrantReconcile], kicked after connect(). The rare "in registry but grant
                // revoked" drive is pruned then (and is also self-healed reactively by the DriveSync
                // 403 unmount + the WS excludedDriveIds drop).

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
                    // Only for a hold: a call answered from a headset/watch, in a push-woken process that never gets a UI.
                    openOrCloseSocket(signInDrives = initialDrives)
                    // No registry fetch on a background wake: a drive activated on another device is found on the
                    // next foreground start (promoteToForeground reconciles).
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: Authenticated branch — mode=headless " +
                            "deferred=[onPostAuthenticated, connect, driveRegistry.start]"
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

                // In the background on a push-capable platform this opens nothing: the next foreground does.
                openOrCloseSocket(signInDrives = initialDrives)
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
                // Resolve read grants off the critical path and prune any live drive we've lost
                // the grant for (rare). Kicked after connect() so the WS refresh has a client.
                scheduleGrantReconcile(isRecentFine = true)
            }
            is YouAuthState.Initializing -> {
                // ignore
            }
            is YouAuthState.Unauthenticated -> {
                disconnect()
                authToken = null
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
     * (`onPostAuthenticated`, `connect`, `driveRegistry.start`) that the
     * headless [onAuthStateChanged] branch skipped.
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
                "driveRegistry.start]"
        }
        scope.launch {
            runPostAuthenticatedOnce()
            openOrCloseSocket(signInDrives = drives)
            startPeerConnections(drives)
            driveRegistry.start(
                onMount = { drive -> mountDrive(drive, persist = false) },
                onUnmount = { driveId -> unmountDrive(driveId, persist = false) },
                initialBaseline = drives.mapTo(HashSet()) { it.drive.alias },
            )
            scheduleRegistryReconcile(drives)
            // Retry point: a cold background wake may have missed the grant fetch on a dead
            // network; the first real foreground open re-runs it (cancel-and-relaunch) and prunes.
            scheduleGrantReconcile(isRecentFine = true)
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
            // Not requireActiveCredentials(): a sign-out racing this launch would throw on a scope with no handler.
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
     * Called by [openOrCloseSocket] only, which holds the lock and has made sure there is no client.
     *
     * @param signInDrives the optional drives the sign-in found, to subscribe to in addition to
     *   [mandatorySyncDrives]: the local DB may not contain the registry file yet. Without them,
     *   `driveRegistry.loadDrives()` reads the (by then populated) local index.
     */
    private suspend fun connect(signInDrives: List<LabeledDrive>?) {
        Logger.i(tag = "AuthLifecycle") { "AuthCC: connect() called (signInDrives=${signInDrives?.size})" }

        // Filter to drives this app token can read — covers reconnects (signInDrives == null →
        // loadDrives()) and the login/promote paths, so an ungranted drive is never put on the
        // WebSocket subscription where it would make the server close the socket.
        val optionalDrives = (signInDrives ?: driveRegistry.loadDrives()).retainGrantedDrives()
        _connectionState.update { it.copy(isConnecting = true) }
        val apps = SocketAppSet(
            // Own-host WebSocket subscribes to own drives only. Peer (owner-hosted) drives get
            // their own per-owner connection via [startPeerConnections] / [PeerWebSocketManager].
            opener = ChatSocketApp(
                AppConfig.APP,
                (mandatorySyncDrives + optionalDrives).filter { it.ownerOdinId == null && !it.drive.alias.ownedByApp() }.map { it.drive },
                eventBus,
                resync = driveSyncManager::resyncDriveAtConnect,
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
        // foreground transition before openOrCloseSocket reconnects).
        wsClient?.isInForeground = foreground
        // #1108: close the WS when backgrounded on a push-capable platform; reconnect on foreground.
        scope.launch {
            openOrCloseSocket()
            // After the socket settles: a reconnect's syncAll covers the drives; a WebSocket kept open (desktop, web) doesn't.
            if (foreground && isOnline.value) driveSyncManager.syncAllFailed()
        }
    }

    /** Keeps the notify WS up while backgrounded on a push-capable platform; held until every reason is released. */
    fun holdWebSocket(reason: String) {
        if (wsHolds.hold(reason)) scope.launch { openOrCloseSocket() }
    }

    fun releaseWebSocket(reason: String) {
        if (wsHolds.release(reason)) scope.launch { openOrCloseSocket() }
    }

    /**
     * The one place that builds, closes or forgets [wsClient]. Opens or closes it to match [wsHoldDecision];
     * everything else changes what that decides from and calls this. Reads it all LIVE inside the lock, so
     * calls in any order converge on the latest state. Idempotent.
     *
     * @param signInDrives see [connect].
     * @param replace build a new client where one is open: a client's drive subscription is fixed when it is built.
     */
    private suspend fun openOrCloseSocket(signInDrives: List<LabeledDrive>? = null, replace: Boolean = false) {
        wsLifecycleMutex.withLock {
            val old = wsClient
            val signedIn = lastAuthenticatedDrives != null
            val authResolved = wsAuthResolved(signedIn, headless, wsHolds.held)
            val action = wsHoldDecision(currentForeground, backgroundSyncViaPush, old != null, authResolved, wsHolds.held, replace)
            if (action == WsHoldAction.CLOSE || action == WsHoldAction.REPLACE) {
                wsClient = null
                old?.close()
            }
            when (action) {
                WsHoldAction.CONNECT -> connect(signInDrives)
                WsHoldAction.REPLACE -> connect(signInDrives = null)
                // A sign-out's state is disconnect()'s to set.
                WsHoldAction.CLOSE -> if (signedIn) {
                    // close() never fires onDisconnected, so the connection is marked offline here: a stale
                    // isOnline would make BackgroundSyncOrchestrator skip the FCM→HTTP background sync.
                    // The outbox stays online: closing the WS by choice says nothing about the network,
                    // and a send finishing in the background must upload then, not on the next foreground.
                    _connectionState.update { connectionStateAfterWsPark(it) }
                    BgTrace.log(BgTrace.wsPark("backgrounded-push-covered"))
                    Logger.i(tag = "AuthLifecycle") {
                        "AuthCC: WS[${old?.instanceId}] closed for background (push-covered)"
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
            scope.launch {
                // Rare and consequential (it closes and reopens the socket), so it says so.
                Logger.i(tag = "AuthLifecycle") {
                    "AuthCC: activation of '${drive.label}' (${drive.drive.alias}) — refreshing " +
                        "drive grants, then rebuilding the WS subscription"
                }
                try {
                    refreshGrantedDriveIds(isRecentFine = false)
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

    private suspend fun disconnect() {
        Logger.i(tag = "AuthLifecycle") {
            "AuthCC: disconnect() begin (wsClient=${wsClient?.let { "WS[${it.instanceId}]" } ?: "null"})"
        }
        // Before driveRegistry.stop() clears the baseline this job diffs against.
        registryReconcileJob?.cancel()
        registryReconcileJob = null
        // Before refreshWsSubscription.cancel(): its prune path calls trigger(), which would re-arm
        // the debouncer — and unmount drives — against a session already being torn down (#1237).
        grantReconcileJob?.cancel()
        grantReconcileJob = null
        // Forget which drives this identity could read. The field is a snapshot of ONE app
        // token's grants, and it outlived the session it belonged to: on the next login
        // retainGrantedDrives() applied the previous token's answer and silently dropped a drive
        // that had been granted in between — the mount decision ran ~700ms before the fresh
        // grants resolved, and nothing re-mounts afterwards.
        //
        // Null is the documented "grants unknown" state that makes retainGrantedDrives a no-op,
        // which is exactly what a fresh connect wants: mount from the local registry and let
        // scheduleGrantReconcile prune in the background.
        grantedDriveIds = null
        _loginMount.value = LoginMount.Idle
        refreshWsSubscription.cancel()
        driveRegistry.stop()
        // Close every per-owner peer websocket so a second login doesn't inherit the first user's
        // community connections.
        peerWebSocketManager.reset()
        peerOwnersMutex.withLock { peerDriveOwners.clear() }
        outboxSync.setOnline(false)
        // First: whatever else waits to open the socket must find the sign-in gone.
        lastAuthenticatedDrives = null
        openOrCloseSocket()
        // After the lock: a background close that held it has set its own state.
        // Keep isConnecting = true so the next login cycle correctly starts in
        // StartupState.Loading.  While logged out the auth state is Unauthenticated,
        // so isConnecting has no visible effect on the UI.
        _connectionState.update { it.copy(isConnected = false, isConnecting = true) }
        driveSyncManager.stop()
        Logger.i(tag = "AuthLifecycle") { "AuthCC: disconnect() end (wsClient nulled)" }
        logLifecycleSnapshot("disconnect end")
    }

    /**
     * Refresh [grantedDriveIds] from the security context. Runs in the **background** (via
     * [scheduleGrantReconcile]), off the connect/loadProfile critical path — the security-context
     * GET (`/auth/context`) has no app-level retry and on a failing network burns its whole
     * HttpTimeout budget (~2.5 min under OkHttp DNS-retry), which used to stall the socket + avatar
     * (#1079). On failure it leaves the set null (prune nothing — degrade to the local registry).
     */
    private suspend fun refreshGrantedDriveIds(isRecentFine: Boolean) {
        val ctx = ZkKeyStore.reread(isRecentFine)
        if (ctx == null) {
            Logger.w(tag = "AuthLifecycle") {
                "AuthCC: security context unavailable — drive-grant filter disabled this cycle"
            }
            grantedDriveIds = null
            return
        }
        val readable = ctx.permissionContext.permissionGroups
            .flatMap { it.driveGrants ?: emptyList() }
            .filter { (it.permissionedDrive.permission.sumOf { p -> p.value } and DrivePermission.Read.value) != 0 }
            .mapTo(mutableSetOf()) { normalizeDriveId(it.permissionedDrive.drive.alias) }
        grantedDriveIds = readable
        Logger.i(tag = "AuthLifecycle") { "AuthCC: readable drive grants resolved (count=${readable.size})" }
    }

    /**
     * Resolve read grants in the background, prune any *live* optional drive we've lost the grant for,
     * and mount again a drive a 403 took down this session once its grant is back (run at sign-in, on the
     * first foreground and on the return from the owner console). Never gates startup. Cancel-and-relaunch so
     * a foreground reopen after a dead-network cold start tries again. Both use
     * `persist = false`: the persisted DriveRegistry stays as it is.
     */
    private fun scheduleGrantReconcile(isRecentFine: Boolean) {
        grantReconcileJob?.cancel()
        grantReconcileJob = scope.launch {
            refreshGrantedDriveIds(isRecentFine)
            val granted = grantedDriveIds ?: return@launch // grants unknown → prune nothing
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
        }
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

internal enum class WsHoldAction { CONNECT, REPLACE, CLOSE, NONE }

/**
 * The action [AuthConnectionCoordinator.openOrCloseSocket] should take: the socket is open while
 * [authResolved] (signed in and out of headless mode, or held) and [shouldKeepWebSocketConnected], and
 * closed otherwise. [wsPresent] = a live wsClient currently exists; [replace] = it should be a new one.
 * Pure so the control flow — including "don't connect before auth resolves" and "signed out closes it" —
 * is unit-tested directly.
 */
internal fun wsHoldDecision(
    foreground: Boolean,
    backgroundSyncViaPush: Boolean,
    wsPresent: Boolean,
    authResolved: Boolean,
    held: Boolean = false,
    replace: Boolean = false,
): WsHoldAction {
    val open = authResolved && shouldKeepWebSocketConnected(foreground, backgroundSyncViaPush, held)
    return when {
        !open -> if (wsPresent) WsHoldAction.CLOSE else WsHoldAction.NONE
        !wsPresent -> WsHoldAction.CONNECT
        replace -> WsHoldAction.REPLACE
        else -> WsHoldAction.NONE
    }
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
