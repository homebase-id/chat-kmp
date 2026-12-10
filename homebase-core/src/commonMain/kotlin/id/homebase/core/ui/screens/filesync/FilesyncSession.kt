package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppPermissionType
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AuthResult
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.core.config.filesyncAppRegistration
import id.homebase.core.filesync.FilesyncProtocol
import kotlinx.coroutines.flow.StateFlow
import kotlin.io.encoding.Base64

/**
 * This device's sign-in to Filesync ([session]), since only the app that owns its drive may write circles, their keys
 * and shares on it. That token does nothing else; the app's own session, keys and credentials never see it. The app's
 * sign-in brings it when it names Filesync in `also_apps`; until then [signInUrl] signs in to Filesync alone. Signing out
 * of the app forgets it.
 */
object FilesyncSession {
    val session = AppSession(FilesyncProtocol.AppSlug)

    // Where the sign-in was kept before one sign-in reached several apps: moved into [session]'s own entry once.
    private const val IDENTITY = "filesync_session_identity"
    private const val TOKEN = "filesync_session_token"
    private const val SHARED_SECRET = "filesync_session_shared_secret"
    private const val APP_KEY = "filesync_session_app_key"
    private val legacy = listOf(IDENTITY, TOKEN, SHARED_SECRET, APP_KEY)

    /** Where the sign-in is kept between runs; tests keep it in memory. */
    internal var store: AppSession.Store
        get() = session.store
        set(value) { session.store = value }

    /** Filesync's token, for the providers that write as Filesync. */
    val credentials: CredentialsManager get() = session.credentials

    val signedIn: StateFlow<Boolean> get() = session.signedIn

    /** Filesync's AppZkK, which locks its circles' keys. */
    val appKey: ByteArray? get() = session.appKey

    /** [restore]s the identity [app] is signed in as; whether Filesync is signed in now. */
    suspend fun restoreFor(app: CredentialsManager): Boolean =
        app.getActiveCredentials()?.domain?.let { restore(it) } ?: false

    /** Loads the stored sign-in when it is [identity]'s; a stored one of another identity is forgotten. */
    suspend fun restore(identity: OdinId): Boolean {
        moveLegacy()
        return session.restore(identity)
    }

    private suspend fun moveLegacy() {
        val token = store.get(TOKEN) ?: return
        val identity = store.get(IDENTITY)
        val secret = store.get(SHARED_SECRET)
        val key = store.get(APP_KEY)
        if (identity != null && secret != null && key != null) {
            runCatching { session.save(AuthResult(token, secret, OdinId(identity), Base64.decode(key))) }
        }
        legacy.forEach(store::remove)
    }

    internal suspend fun save(result: AuthResult) = session.save(result)

    internal suspend fun use(filesync: ApiCredentials, key: ByteArray) = session.use(filesync, key)

    suspend fun forget() {
        legacy.forEach(store::remove)
        session.forget()
    }

    /**
     * The browser URL that signs [identity] in to Filesync; [onDone] hears whether it worked. It asks for
     * ReadConnections, which sharing needs; an installed Filesync gets it only through the
     * owner's app page ([sharingPermissions]).
     */
    suspend fun signInUrl(flow: YouAuthFlowManager, identity: OdinId, onDone: suspend (Boolean) -> Unit): String =
        flow.authorize(
            identity = identity,
            appId = filesyncAppRegistration.appId,
            appName = filesyncAppRegistration.name,
            appSlug = FilesyncProtocol.AppSlug,
            drives = filesyncAppRegistration.drives,
            permissions = sharingPermissions,
            otherApp = { result -> onDone(result.mapCatching { save(it) }.isSuccess) },
        )

    val sharingPermissions = listOf(AppPermissionType.ReadConnections)
}
