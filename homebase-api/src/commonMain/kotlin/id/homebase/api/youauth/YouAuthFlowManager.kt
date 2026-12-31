package id.homebase.api.youauth

import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.runtime.Immutable
import co.touchlab.kermit.Logger
import id.homebase.api.browser.RedirectConfig
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.http.UriBuilder
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.crypto.EccKeyPair
import id.homebase.api.crypto.EccKeySize
import id.homebase.api.crypto.generateEccKeyPair
import id.homebase.api.crypto.publicKeyToJwkBase64Url
import id.homebase.api.decodeUrl
import id.homebase.api.device.deviceDisplayName
import id.homebase.api.exception.AuthInProgressException
import id.homebase.api.generateUuidBytes
import id.homebase.api.generateUuidString
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureKeyValueStore
import id.homebase.api.storage.SecureStorage
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.share.NotificationExtensionStore
import id.homebase.api.share.ShareAuthBridge
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Authentication state for the YouAuth flow. */
@Immutable
sealed interface YouAuthState {
    /** Initial state before stores state is loaded */
    data object Initializing : YouAuthState

    /** User is not authenticated */
    data object Unauthenticated : YouAuthState

    /** Authentication flow is in progress */
    data object Authenticating : YouAuthState

    /** User is authenticated with valid tokens */
    data class Authenticated(
        val identity: OdinId,
        val clientAuthToken: String,
        val sharedSecret: String
    ) : YouAuthState

    /** Authentication failed with an error */
    data class Error(val message: String) : YouAuthState
}

/** Internal state for the auth code flow. */
private data class AuthCodeFlowState(
    val identity: OdinId,
    val password: SecureByteArray,
    val keyPair: EccKeyPair,
    val again: Boolean = false,
)

/**
 * [AuthCodeFlowState] flattened for persistence across a full-page redirect (web seamless
 * login). The popup flow keeps the app — and the in-memory [AuthCodeFlowState] — alive; the
 * redirect flow reloads the whole app, so everything `completeAuth` needs must survive in
 * storage. The private key inside [keyPair] is already encrypted with [passwordB64]'s bytes.
 */
@Serializable
private data class PersistedRedirectFlow(
    val identityDomain: String,
    val passwordB64: String,
    val keyPair: EccKeyPair,
    val state: String
)

/**
 * Manages the complete YouAuth authentication flow with state management. Uses YouAuthProvider for
 * HTTP operations.
 *
 * This is the recommended entry point for UI components like LoginViewModel.
 */
class YouAuthFlowManager(
    private val driveSyncManager: DriveSyncManager,
    private val credentialsManager: CredentialsManager,
    private val httpClient: HttpClient,
    private val driveFileProviderCached: DriveFileProviderCached,
    private val contactInfo: ContactInfoGateway,
    // Platform-level cache teardown invoked during logout, alongside the per-cache
    // clearCaches() calls below. Injected from the module that owns platform
    // singletons (homebase-core) so this class doesn't have to depend on coil3 or
    // on FileOperationsProvider directly. Default no-op keeps existing tests and
    // any construction path that doesn't care about platform caches working.
    private val clearPlatformCaches: suspend () -> Unit = {},
    // Runs on every logout, bounded by the caller, and never blocks it. False: the session is dead, so nothing server-side can work.
    private val beforeLogout: suspend (hasSession: Boolean) -> Unit = {},
    // Ends every sign-in, with its credentials set and before the state says Authenticated; never runs for a restored session.
    private val afterSignIn: suspend () -> Unit = {},
    // The other apps this one acts for: their tokens come with this app's own sign-in, and go with its sign-out.
    val alsoApps: List<AppSession> = emptyList(),
    appSignInStore: KeyValueStore = SecureKeyValueStore,
    // Sign-ins an older version kept elsewhere: read at the first start without any, removed once kept.
    readOldSignIns: (OdinId) -> Map<String, AppSignIn>? = { null },
    removeOldSignIns: () -> Unit = {},
) {
    // The end of a sign-in and a whole sign-out: one comes wholly before the other.
    private val sessionLock = Mutex()

    private val _signInAgainResults = MutableSharedFlow<SignInAgainResult>(extraBufferCapacity = 4)

    /** Whether each sign-in again finished, every app's answer kept; false too when sign-out ends one. */
    val signInAgainResults: SharedFlow<SignInAgainResult> = _signInAgainResults.asSharedFlow()

    private val _authState = MutableStateFlow<YouAuthState>(YouAuthState.Initializing)
    val authState: StateFlow<YouAuthState> = _authState.asStateFlow()

    private val scope = CoroutineScope(Job() + ioDispatcher)

    private val appSignIns = AppSignInKeeper(alsoApps, appSignInStore, readOldSignIns, removeOldSignIns, ::deleteClientLater)

    // Registry for callback routing
    private val callbackRegistry = mutableMapOf<String, AuthCodeFlowState>()

    private val _replacedSignIns = MutableSharedFlow<ApiCredentials>(extraBufferCapacity = 4)

    val replacedSignIns: SharedFlow<ApiCredentials> = _replacedSignIns.asSharedFlow()

    // True once handleCallback() is invoked, preventing onAppResumed from cancelling a
    // finalization that is still in-flight on a slow network.
    @Volatile private var callbackReceived = false

    companion object {
        private val TAG = "YouAuthFlowManager"
        private val json = Json { ignoreUnknownKeys = true }
    }

    init {
        scope.launch {
            try {
                restoreSession()
            } catch (e: Exception) {
                Logger.e(
                    throwable = e,
                    tag = TAG
                ) { "Error checking existing session: ${e.message}" }
            }
        }
        scope.launch {
            combine(credentialsManager.credentialsFlow, ZkKeyStore.keyChanges) { _, _ -> }.collect { shareChatDriveKeys() }
        }
    }

    // Under the session lock, so a sign-out comes wholly before (and nothing is shared) or after (and clears it).
    private suspend fun shareChatDriveKeys() = sessionLock.withLock {
        val identity = credentialsManager.getActiveDomain() ?: return@withLock
        try {
            NotificationExtensionStore.publishChatDriveKeys(identity, ZkKeyStore.chatDriveKeys())
        } catch (e: Exception) {
            // The class only: a parse failure's message quotes the stored keys.
            Logger.e(tag = TAG) { "The Chat drive's keys weren't shared with the notification extension: ${e::class.simpleName}" }
        }
    }

    /** Handle an authorization callback URL. */
    suspend fun handleCallback(url: String) {
        callbackReceived = true
        try {
            Logger.d(tag = TAG) { "Received callback: $url" }

            val query = url.substringAfter("?", "")
            if (query.isEmpty()) {
                Logger.e(tag = TAG) { "Missing query params in callback URL" }
                cancelAuth()
                return
            }

            val params =
                query.split("&").associate {
                    val parts = it.split("=", limit = 2)
                    parts[0] to (parts.getOrNull(1) ?: "")
                }

            val state = decodeUrl(params["state"] ?: "")
            if (state.isEmpty()) {
                Logger.e(tag = TAG) { "Missing state parameter in callback URL" }
                cancelAuth()
                return
            }

            completeAuth(url, state, params)
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Error handling callback" }
        }
    }

    /** Check if there are stored credentials and restore session. */
    suspend fun restoreSession() {
        if (CredentialStorage.hasStoredCredentials()) {
            val credentials = CredentialStorage.getCredentials()
            if (credentials != null) {
                val identity = credentials.identity
                val apiCredentials = ApiCredentials.create(
                    identity,
                    SecureStorage.get(YouAuthStorageKeys.CLIENT_AUTH_TOKEN)!!,
                    SecureByteArray(SecureStorage.get(YouAuthStorageKeys.SHARED_SECRET)!!)
                )
                // Before the credentials: what starts on them may already look for the other apps' sign-ins.
                stepOrLog("load the other apps' sign-ins") { appSignIns.load(identity) }
                credentialsManager.setActiveCredentials(apiCredentials)

                // We don't have the raw tokens here, but we know we're authenticated
                _authState.value =
                    YouAuthState.Authenticated(
                        identity = identity,
                        clientAuthToken = credentials.clientAuthToken,
                        // decided to ditch the old http code Not
                        // needed since OdinClient is configured
                        sharedSecret = Base64.encode(credentials.sharedSecret.unsafeBytes)
                    )
                ShareAuthBridge.setAuthenticated(true, identity.domainName)
                NotificationExtensionStore.publishCredentials(apiCredentials)
                Logger.i(tag = TAG) { "Session restored for $identity" }
                return
            }
        }

        // If we got here, we are not authenticated
        _authState.value = YouAuthState.Unauthenticated
    }

    /**
     * Start the authentication flow.
     *
     * @param identity The user's identity (e.g., "user.homebase.id")
     * @param scope CoroutineScope for launching browser
     * @param appId Application ID
     * @param appName Application name
     * @param appSlug Application slug (e.g. "chat"). Sent as the client_id when given, and the
     *   server needs it when it still has to register the app; it no longer derives one from the name.
     * @param drives List of drive access requests
     * @param persistForRedirect Persist the flow state (ECC key pair, password, CSRF state) to
     *   [SecureStorage] so `completeAuth` can restore it after a full-page navigation. Used by
     *   the web seamless-login path, which redirects the top window to the authorize endpoint
     *   (unloading the app) instead of opening a popup. See issue #853.
     * @param again Sign in again for the app's zero-knowledge key. A failure changes nothing; on success the replaced
     *   sign-in goes out on [replacedSignIns].
     */
    suspend fun authorize(
        identity: OdinId,
        appId: String,
        appName: String,
        appSlug: String? = null,
        drives: List<TargetDriveAccessRequest> = emptyList(),
        permissions: List<AppPermissionType>? = null,
        circlePermissions: List<AppCirclePermissionType>? = null,
        circleDrives: List<TargetDriveAccessRequest>? = null,
        circles: List<String>? = null,
        clientFriendlyName: String? = null,
        persistForRedirect: Boolean = false,
        again: Boolean = false,
        // A sign-in again's result on [signInAgainResults] carries it.
        signInId: String = generateUuidString(),
    ): String {
        val signedIn = _authState.value is YouAuthState.Authenticated
        if (_authState.value == YouAuthState.Authenticating || signedIn != again) {
            Logger.e(tag = TAG) { "Can't start a sign-in (again=$again) in ${_authState.value::class.simpleName}" }
            throw AuthInProgressException()
        }

        if (!again) _authState.value = YouAuthState.Authenticating
        try {
            // Generate key pair for ECDH
            val password = SecureByteArray(generateUuidBytes())
            val keyPair = generateEccKeyPair(password, EccKeySize.P384, 1)

            // Generate unique state for CSRF protection and callback routing
            val state = signInId
            val authCodeFlowState = AuthCodeFlowState(identity, password, keyPair, again)

            callbackRegistry[state] = authCodeFlowState

            if (persistForRedirect) {
                SecureStorage.put(
                    YouAuthStorageKeys.PENDING_REDIRECT_FLOW,
                    json.encodeToString(
                        PersistedRedirectFlow.serializer(),
                        PersistedRedirectFlow(
                            identityDomain = identity.domainName,
                            passwordB64 = Base64.encode(password.unsafeBytes),
                            keyPair = keyPair,
                            state = state
                        )
                    )
                )
            }

            // Build redirect URI
            val redirectUri = RedirectConfig.buildRedirectUri(appId)

            // Build permission request
            val permissionRequest =
                AppAuthorizationParams.create(
                    appName = appName,
                    appId = appId,
                    appSlug = appSlug,
                    friendlyName = clientFriendlyName ?: deviceDisplayName(),
                    drives = drives,
                    circleDrives = circleDrives,
                    circles = circles,
                    permissions = permissions?.map { it.value },
                    circlePermissions = circlePermissions?.map { it.value },
                    returnUrl = redirectUri
                )

            // Build authorization request. The slug is the same on every identity, so a device
            // that never learned this identity's app id still finds the registration (odin-core #1933).
            val authRequest =
                YouAuthorizationParams(
                    clientId = appSlug ?: appId,
                    clientType = ClientType.app,
                    clientInfo = clientFriendlyName ?: deviceDisplayName(),
                    publicKey = publicKeyToJwkBase64Url(keyPair.publicKey),
                    permissionRequest = permissionRequest.toJson(),
                    state = state,
                    redirectUri = redirectUri,
                    zkAppKey = true,
                    alsoApps = alsoApps.map { it.app.slug },
                )

            val authorizeEndpoint = "https://$identity/api/v2/youauth/authorize"
            // The query holds the CSRF state, so only the endpoint is logged
            Logger.d(tag = TAG) { "Authorize: $authorizeEndpoint" }
            val authorizeUrl =
                UriBuilder(authorizeEndpoint)
                    .apply { query = authRequest.toQueryString() }
                    .toString()

            // One sign-in again at a time: an older one left in a browser no longer lands, and hears so.
            if (again) {
                val dropped = callbackRegistry.filter { (key, flow) -> flow.again && key != state }.keys
                callbackRegistry.keys.removeAll(dropped)
                dropped.forEach { _signInAgainResults.tryEmit(SignInAgainResult(it, false, dropped = true)) }
            }
            return authorizeUrl
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Error starting authorization" }
            if (!again) _authState.value = YouAuthState.Error(e.message ?: "Unknown error")
            throw e
        }
    }

    /** Complete the authentication flow after browser callback. */
    private suspend fun completeAuth(url: String, state: String, queryParams: Map<String, String>) {
        // Taken out at once: a callback being finished is no longer a pending sign-in for another to drop.
        val authCodeFlowState = callbackRegistry.remove(state) ?: restorePersistedRedirectFlow(state)
        if (authCodeFlowState == null) {
            // Duplicate or late callback — registry entry was already consumed.
            // Don't stomp on the current _authState.
            Logger.d(tag = TAG) { "Ignoring callback for state $state — no pending flow (likely duplicate delivery)" }
            return
        }

        var signedIn = false
        try {
            if (!url.contains("/authorization-code-callback")) {
                throw Exception("Missing /authorization-code-callback")
            }

            val identity = try {
                OdinId(decodeUrl(queryParams["identity"] ?: ""))
            } catch (_: Exception) {
                throw Exception("Invalid query param: identity")
            }
            if (authCodeFlowState.again && identity != authCodeFlowState.identity) {
                throw Exception("Signed in again as $identity, not ${authCodeFlowState.identity}")
            }

            val publicKey = decodeUrl(queryParams["public_key"] ?: "")
            if (publicKey.isEmpty()) throw Exception("Missing query param: public_key")

            val salt = decodeUrl(queryParams["salt"] ?: "")
            if (salt.isEmpty()) throw Exception("Missing query param: salt")

            if (authCodeFlowState.again && !signInAgainStillWanted(authCodeFlowState.identity, credentialsManager.getActiveCredentials())) {
                Logger.i(tag = TAG) { "Dropping a sign-in again: ${authCodeFlowState.identity} is no longer signed in" }
                return
            }

            // Create unauthenticated client for token exchange
            val provider = YouAuthProvider(httpClient, authCodeFlowState.identity)

            // Finalize authentication
            val result =
                provider.finalizeAuthentication(
                    identity = identity,
                    keyPair = authCodeFlowState.keyPair,
                    password = authCodeFlowState.password,
                    publicKey = publicKey,
                    salt = salt
                )

            signedIn = sessionLock.withLock { keep(authCodeFlowState, result) }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Error completing auth (again=${authCodeFlowState.again})" }
            if (!authCodeFlowState.again) _authState.value = YouAuthState.Error(e.message ?: "Unknown error")
        } finally {
            SecureStorage.remove(YouAuthStorageKeys.PENDING_REDIRECT_FLOW)
            callbackReceived = false
            if (authCodeFlowState.again) _signInAgainResults.tryEmit(SignInAgainResult(state, signedIn))
        }
    }

    // Under the session lock, so a sign-out comes wholly before (and this one's tokens go) or after (and clears them).
    private suspend fun keep(authCodeFlowState: AuthCodeFlowState, result: AuthResult): Boolean {
        val apiCredentials = ApiCredentials.create(result.identity, result.clientAuthToken, SecureByteArray(result.sharedSecret))
        val replaced = if (authCodeFlowState.again) credentialsManager.getActiveCredentials() else null
        if (authCodeFlowState.again && !signInAgainStillWanted(authCodeFlowState.identity, replaced)) {
            Logger.i(tag = TAG) { "Dropping a sign-in again: ${authCodeFlowState.identity} is no longer signed in" }
            result.allTokens().forEach(::deleteClientLater)
            return false
        }
        try {
            result.zkAppKey?.let(ZkKeyStore::saveAppKey)
            CredentialStorage.saveCredentials(
                identity = result.identity,
                clientAuthToken = result.clientAuthToken,
                sharedSecret = Base64.decode(result.sharedSecret)
            )
        } catch (e: Exception) {
            // Not kept, so not left registered either.
            result.allTokens().forEach(::deleteClientLater)
            throw e
        }
        // Before the credentials: what starts on them may already look for the other apps' sign-ins.
        appSignIns.replace(result.identity, result.apps)
        credentialsManager.setActiveCredentials(apiCredentials)
        // Not cancellable: the credentials are kept by now, and a caller that goes away mustn't leave the sign-in half done.
        withContext(NonCancellable) { stepOrLog("afterSignIn") { afterSignIn() } }

        _authState.value =
            YouAuthState.Authenticated(
                identity = result.identity,
                clientAuthToken = result.clientAuthToken,
                sharedSecret = result.sharedSecret
            )

        ShareAuthBridge.setAuthenticated(true, result.identity.domainName)
        NotificationExtensionStore.publishCredentials(apiCredentials)
        Logger.i(tag = TAG) { "Authentication completed successfully for ${result.identity}" }
        replaced?.let { _replacedSignIns.tryEmit(it) }
        return true
    }

    /**
     * Restore a redirect-flow [AuthCodeFlowState] persisted by [authorize] with
     * `persistForRedirect = true`. Returns null unless a persisted flow exists AND its CSRF
     * `state` matches the callback's — a mismatched state means the callback is stale or forged
     * and must not consume the pending flow's key material.
     *
     * On success, flips [authState] to [YouAuthState.Authenticating]: this app instance booted
     * fresh after the redirect (restoreSession found no credentials and reported
     * Unauthenticated), and the token exchange is now genuinely in progress.
     */
    private fun restorePersistedRedirectFlow(state: String): AuthCodeFlowState? {
        val serialized = SecureStorage.get(YouAuthStorageKeys.PENDING_REDIRECT_FLOW) ?: return null
        return try {
            val persisted = json.decodeFromString(PersistedRedirectFlow.serializer(), serialized)
            if (persisted.state != state) {
                Logger.w(tag = TAG) { "Persisted redirect flow state mismatch — ignoring callback" }
                null
            } else {
                _authState.value = YouAuthState.Authenticating
                AuthCodeFlowState(
                    identity = OdinId(persisted.identityDomain),
                    password = SecureByteArray(persisted.passwordB64),
                    keyPair = persisted.keyPair
                )
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Failed to restore persisted redirect flow" }
            SecureStorage.remove(YouAuthStorageKeys.PENDING_REDIRECT_FLOW)
            null
        }
    }

    /**
     * Logout and clear credentials.
     *
     * Every teardown step is individually guarded: once we've decided to log out, no single
     * failing step may block the `_authState` flip below. A corrupted shared secret or DB key
     * makes calls like [DriveSyncManager.clearStorage] throw, and an unguarded throw here used
     * to leave the app wedged half-authenticated with a dead logout button — recoverable only
     * by clearing app data.
     *
     * Pass [force] to skip the backend notify entirely (dev menu escape hatch) — the server
     * round-trip needs valid credentials, which is exactly what's broken in that state.
     */
    suspend fun logout(force: Boolean = false) = sessionLock.withLock { logoutLocked(force) }

    private suspend fun logoutLocked(force: Boolean) {
        stepOrLog("beforeLogout") { beforeLogout(!force) }

        // Notify the backend first — this needs valid credentials.
        if (!force) {
            try {
                val credentials = CredentialStorage.getCredentials()
                if (credentials != null) {
                    val provider = YouAuthProvider(httpClient, credentials.identity)
                    provider.logout()
                }
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "Error during logout" }
            }
        }

        // Tear down background work that reads credentials BEFORE nulling them.
        // Closes every DriveSync and empties driveSyncs so no round starts against
        // cleared credentials (was a source of uncaught
        // IllegalStateException: No active credentials set). stop() is idempotent;
        // AuthConnectionCoordinator.disconnect() will call it again when the
        // authState flip below lands.
        stepOrLog("driveSyncManager.stop") { driveSyncManager.stop() }

        // Wipe all identity-scoped state BEFORE flipping _authState to Unauthenticated.
        // Emitting Unauthenticated tears down the authenticated nav graph (and with it
        // SettingsViewModel.viewModelScope, which is the coroutine currently running
        // this logout). If we emit first, driveSyncManager.clearStorage() — and any
        // other cache clears — get cancelled mid-flight, leaving stale DB rows behind.
        //
        // Credentials go first. They are what "logged in" actually means: CredentialStorage is
        // the persistent copy that restoreSession() reads on the next launch, so if it survives,
        // the user is silently signed back in no matter what the UI showed. Everything below it
        // is cache/row cleanup — worth doing, but none of it can un-log-you-out. Ordering the
        // fragile DB teardown ahead of the credential wipe (as this used to) meant a throwing
        // clearStorage() left the Keychain populated.
        stepOrLog("removeActiveCredentials") { credentialsManager.removeActiveCredentials() }
        stepOrLog("clearCredentials") { CredentialStorage.clearCredentials() }
        stepOrLog("clearZkKeys") { ZkKeyStore.clear() }
        stepOrLog("clear the other apps' sign-ins") { appSignIns.clear(deleteOnServer = !force) }
        // A sign-in-again still open in a browser tab must not land on the next session.
        stepOrLog("clearPendingFlows") {
            val pendingAgain = callbackRegistry.filterValues { it.again }.keys
            callbackRegistry.clear()
            pendingAgain.forEach { _signInAgainResults.tryEmit(SignInAgainResult(it, false, dropped = true)) }
        }
        stepOrLog("clearAuth") { ShareAuthBridge.clearAuth() }
        stepOrLog("clearNotificationCredentials") { NotificationExtensionStore.clearCredentials() }

        stepOrLog("clearStorage") { driveSyncManager.clearStorage() }
        stepOrLog("driveFileProvider.clearCaches") { driveFileProviderCached.clearCaches() }
        stepOrLog("contactInfo.clearCaches") { contactInfo.clearCaches() }
        // Platform caches (Coil memory cache, orphan coil3_disk_cache dir, anything
        // else the app-level module wants to flush).
        stepOrLog("clearPlatformCaches") { clearPlatformCaches() }

        _authState.value = YouAuthState.Unauthenticated
        Logger.i(tag = TAG) { "User logged out" }
    }


    // Off the sign-in's and sign-out's path, as the app's own replaced sign-in is: a slow network mustn't hold them up.
    private fun deleteClientLater(credentials: ApiCredentials) {
        scope.launch {
            stepOrLog("delete a sign-in of ${credentials.domain}") {
                ClientRegistrationApi(httpClient, CredentialsManager().apply { setActiveCredentials(credentials) }).deleteThisClient()
            }
        }
    }

    /** Check if authentication is in progress. */
    val isAuthenticating: Boolean
        get() = _authState.value == YouAuthState.Authenticating

    /**
     * Cancel the current authentication flow. Call this when the user cancels the browser or
     * navigates away.
     */
    suspend fun cancelAuth() {
        if (_authState.value == YouAuthState.Authenticating) {
            Logger.i(tag = TAG) { "Authentication cancelled by user" }
            callbackRegistry.clear()
            SecureStorage.remove(YouAuthStorageKeys.PENDING_REDIRECT_FLOW)
            callbackReceived = false
            _authState.value = YouAuthState.Unauthenticated
            credentialsManager.removeActiveCredentials()
        }
    }

    /**
     * Called when the app resumes from background. If we were authenticating and come back without
     * a callback, the user likely cancelled.
     *
     * @param delayMs Optional delay to wait for callback before cancelling (default 500ms)
     */
    suspend fun onAppResumed(delayMs: Long = 500) {
        // If the deep-link callback already arrived, do not interfere — finalizeAuthentication()
        // may still be running on a slow network and we must not cancel it.
        if (callbackReceived) return

        if (_authState.value == YouAuthState.Authenticating) {
            // Wait a short time for callback to potentially arrive
            delay(delayMs)

            // If still authenticating and no callback arrived, assume user cancelled
            if (!callbackReceived && _authState.value == YouAuthState.Authenticating) {
                Logger.i(tag = TAG) { "App resumed without auth callback, assuming user cancelled" }
                cancelAuth()
            }
        }
    }
}

/** Runs one step that must not stop the steps after it, logging its failure. Cancellation is rethrown: it means our own scope is going away. */
internal suspend fun stepOrLog(name: String, step: suspend () -> Unit) {
    try {
        step()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(throwable = e, tag = "YouAuth") { "Step '$name' failed — continuing" }
    }
}

private fun AuthResult.allTokens(): List<ApiCredentials> =
    listOf(ApiCredentials.create(identity, clientAuthToken, SecureByteArray(sharedSecret))) + apps.mapNotNull { it.signIn?.credentials(identity) }

/** [dropped]: a newer sign-in again or a sign-out ended it before it landed; nothing failed. */
data class SignInAgainResult(val signInId: String, val signedIn: Boolean, val dropped: Boolean = false)

internal fun signInAgainStillWanted(identity: OdinId, signedIn: ApiCredentials?): Boolean = signedIn?.domain == identity
