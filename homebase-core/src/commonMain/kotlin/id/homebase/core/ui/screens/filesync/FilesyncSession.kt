package id.homebase.core.ui.screens.filesync

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AuthResult
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.core.config.filesyncAppRegistration
import id.homebase.core.filesync.FilesyncProtocol
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** This device's sign-in to Filesync ([session]): only the app that owns its drive may write circles, their keys and shares on it. */
object FilesyncSession {
    val session = AppSession(FilesyncProtocol.AppSlug)

    // Where the sign-in was kept before it had one entry, moved there once.
    private const val IDENTITY = "filesync_session_identity"
    private const val TOKEN = "filesync_session_token"
    private const val SHARED_SECRET = "filesync_session_shared_secret"
    private const val APP_KEY = "filesync_session_app_key"
    private val legacy = listOf(IDENTITY, TOKEN, SHARED_SECRET, APP_KEY)
    private var legacyMoved = false
    private val moving = Mutex()
    private const val TAG = "FilesyncSession"

    /** [restore]s the identity [app] is signed in as; whether Filesync is signed in now. */
    suspend fun restoreFor(app: CredentialsManager): Boolean =
        app.getActiveCredentials()?.domain?.let { restore(it) } ?: false

    // The sign-in's own restore skips the old entries: they move on the first restore here, which sharing does at its start.
    suspend fun restore(identity: OdinId): Boolean {
        if (session.signedIn.value) return true
        moving.withLock { if (!legacyMoved) moveLegacy(identity) }
        return session.restore(identity)
    }

    private suspend fun moveLegacy(signingIn: OdinId) {
        val store = session.store
        val token = store.get(TOKEN)
        val identity = store.get(IDENTITY)
        val secret = store.get(SHARED_SECRET)
        val key = store.get(APP_KEY)
        // Only once they could be read: a locked keychain leaves them for the next restore.
        legacyMoved = true
        if (token == null) return
        // A sign-in kept the new way is newer than the old entries.
        if (!session.isStored && identity.equals(signingIn.domainName, ignoreCase = true) && secret != null && key != null) {
            try {
                session.save(AuthResult(token, secret, signingIn, Base64.decode(key)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "the old Filesync sign-in didn't move" }
            }
        }
        legacy.forEach(store::remove)
    }

    suspend fun forget() {
        legacy.forEach(session.store::remove)
        legacyMoved = false
        session.forget()
    }

    /**
     * The browser URL that signs [identity] in to Filesync alone, which renews its sign-in on any server; [onDone] hears
     * whether it worked. It asks for the ReadConnections sharing needs, which an installed Filesync gets only through
     * the owner's app page.
     */
    suspend fun signInUrl(flow: YouAuthFlowManager, identity: OdinId, onDone: suspend (Boolean) -> Unit): String =
        flow.authorize(
            identity = identity,
            appId = filesyncAppRegistration.appId,
            appName = filesyncAppRegistration.name,
            appSlug = FilesyncProtocol.AppSlug,
            drives = filesyncAppRegistration.drives,
            permissions = filesyncAppRegistration.permissions,
            otherApp = { result -> onDone(result.mapCatching { session.save(it) }.isSuccess) },
        )
}
